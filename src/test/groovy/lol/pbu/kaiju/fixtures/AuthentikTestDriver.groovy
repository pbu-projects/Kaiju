package lol.pbu.kaiju.fixtures

import com.nimbusds.jose.util.JSONObjectUtils
import io.micronaut.http.HttpRequest
import io.micronaut.http.cookie.Cookie

import java.net.CookieHandler
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient as JavaHttpClient
import java.net.http.HttpRequest as JavaHttpRequest
import java.net.http.HttpResponse as JavaHttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * Drives live browser sign-in and admin calls against Authentik during integration tests.
 *
 * <p>Uses Java's built-in {@link JavaHttpClient} instead of Micronaut's HTTP client because:
 * <ul>
 *   <li>It plugs into a custom {@link CookieHandler} so login and session cookies carry across
 *       steps like a real browser (including {@code Secure} cookies over local {@code http://localhost}).</li>
 *   <li>Each flow can choose whether to follow redirects or stop at every {@code 302}/{@code 303}
 *       hop to inspect {@code Location} and {@code Set-Cookie} headers.</li>
 *   <li>Tests create this helper as a plain {@code @Shared} object outside Micronaut's app context.</li>
 *   <li>It returns raw responses and headers for every status code without throwing on {@code 3xx}/{@code 4xx}.</li>
 * </ul>
 */
class AuthentikTestDriver {

    private static final String HEADER_SET_COOKIE = "Set-Cookie"

    private final String baseUrl
    private final String issuer
    private final String jwksUrl
    private final String clientId
    private final String clientSecret
    private final String defaultRedirectUri

    AuthentikTestDriver(
            String baseUrl = "http://localhost:9000",
            String issuer = "http://localhost:9000/application/o/kaiju/",
            String jwksUrl = "http://localhost:9000/application/o/kaiju/jwks/",
            String clientId = "kaiju-client",
            String clientSecret = "kaiju-secret",
            String defaultRedirectUri = "http://localhost:8080/oauth/callback/authentik"
    ) {
        this.baseUrl = baseUrl
        this.issuer = issuer
        this.jwksUrl = jwksUrl
        this.clientId = clientId
        this.clientSecret = clientSecret
        this.defaultRedirectUri = defaultRedirectUri
    }

    String getBaseUrl() {
        return baseUrl
    }

    String getIssuer() {
        return issuer
    }

    String getJwksUrl() {
        return jwksUrl
    }

    String getClientId() {
        return clientId
    }

    String getClientSecret() {
        return clientSecret
    }

    String getDefaultRedirectUri() {
        return defaultRedirectUri
    }

    CookieHandler createCookieJar(Map<String, String> cookies = [:]) {
        return new CookieHandler() {
            @Override
            Map<String, List<String>> get(URI uri, Map<String, List<String>> requestHeaders) {
                Map<String, List<String>> map = [:]
                if (!cookies.isEmpty()) {
                    String cookieStr = cookies.collect { k, v -> "${k}=${v}" }.join("; ")
                    map.put("Cookie", [cookieStr])
                }
                return map
            }

            @Override
            void put(URI uri, Map<String, List<String>> responseHeaders) {
                List<String> setCookieHeaders = responseHeaders.find { k, v -> HEADER_SET_COOKIE.equalsIgnoreCase(k) }?.value
                if (setCookieHeaders == null) {
                    return
                }
                setCookieHeaders.each { header ->
                    parseCookieHeader(header, cookies)
                }
            }
        }
    }

    private static void parseCookieHeader(String header, Map<String, String> cookies) {
        String[] parts = header.split(";")
        String[] nameValue = parts[0].split("=", 2)
        if (nameValue.length != 2) {
            return
        }
        String name = nameValue[0].trim()
        String value = nameValue[1].trim()
        boolean isExpired = parts.any { part ->
            String trimmed = part.trim().toLowerCase(Locale.ROOT)
            trimmed == "max-age=0" || trimmed.startsWith("max-age=-")
        }
        if (isExpired || value.isEmpty() || value == "\"\"") {
            cookies.remove(name)
        } else {
            cookies[name] = value
        }
    }

    void loginUserToAuthentik(CookieHandler handler, String username, String password = "KaijuCommunity2026!") {
        // Uses Java's HttpClient instead of Micronaut's; see class Javadoc.
        JavaHttpClient.newBuilder()
                .version(JavaHttpClient.Version.HTTP_1_1)
                .followRedirects(JavaHttpClient.Redirect.NORMAL)
                .cookieHandler(handler)
                .connectTimeout(Duration.ofSeconds(5))
                .build()
                .withCloseable { client ->
                    JavaHttpRequest initReq = JavaHttpRequest.newBuilder()
                            .uri(URI.create("${baseUrl}/api/v3/flows/executor/default-authentication-flow/?query="))
                            .GET()
                            .build()
                    JavaHttpResponse<String> initResp = client.send(initReq, JavaHttpResponse.BodyHandlers.ofString())
                    ensureSuccessStatus(initResp, "Authentik login flow initialization")

                    String idPayload = """{"component": "ak-stage-identification", "uid_field": "${username}"}"""
                    JavaHttpRequest idReq = JavaHttpRequest.newBuilder()
                            .uri(URI.create("${baseUrl}/api/v3/flows/executor/default-authentication-flow/?query="))
                            .header("Content-Type", "application/json")
                            .POST(JavaHttpRequest.BodyPublishers.ofString(idPayload))
                            .build()
                    JavaHttpResponse<String> idResp = client.send(idReq, JavaHttpResponse.BodyHandlers.ofString())
                    ensureSuccessStatus(idResp, "Authentik identification step for '${username}'")

                    String passPayload = """{"component": "ak-stage-password", "password": "${password}"}"""
                    JavaHttpRequest passReq = JavaHttpRequest.newBuilder()
                            .uri(URI.create("${baseUrl}/api/v3/flows/executor/default-authentication-flow/?query="))
                            .header("Content-Type", "application/json")
                            .POST(JavaHttpRequest.BodyPublishers.ofString(passPayload))
                            .build()
                    JavaHttpResponse<String> passResp = client.send(passReq, JavaHttpResponse.BodyHandlers.ofString())
                    ensureSuccessStatus(passResp, "Authentik password step for '${username}'")
                }
    }

    private static void ensureSuccessStatus(JavaHttpResponse<String> response, String step) {
        int status = response.statusCode()
        if (status < 200 || status >= 400) {
            throw new IllegalStateException("${step} failed with status ${status}: ${response.body()}")
        }
    }

    Map<String, String> obtainLiveTokens(
            String username,
            String password = "KaijuCommunity2026!",
            String scope = "openid email profile"
    ) {
        Map<String, String> cookies = [:]
        CookieHandler handler = createCookieJar(cookies)

        loginUserToAuthentik(handler, username, password)

        // Uses Java's HttpClient instead of Micronaut's; see class Javadoc.
        return JavaHttpClient.newBuilder()
                .version(JavaHttpClient.Version.HTTP_1_1)
                .followRedirects(JavaHttpClient.Redirect.NEVER)
                .cookieHandler(handler)
                .connectTimeout(Duration.ofSeconds(5))
                .build()
                .withCloseable { authClient ->
                    String encodedScope = URLEncoder.encode(scope, StandardCharsets.UTF_8).replace("+", "%20")
                    String authUrl = "${baseUrl}/application/o/authorize/?" +
                            "client_id=${URLEncoder.encode(clientId, StandardCharsets.UTF_8)}&" +
                            "response_type=code&" +
                            "redirect_uri=${URLEncoder.encode(defaultRedirectUri, StandardCharsets.UTF_8)}&" +
                            "scope=${encodedScope}"
                    JavaHttpRequest authReq = JavaHttpRequest.newBuilder()
                            .uri(URI.create(authUrl))
                            .GET()
                            .build()
                    JavaHttpResponse<String> authResp = authClient.send(authReq, JavaHttpResponse.BodyHandlers.ofString())

                    String redirectLocation = authResp.headers().firstValue("Location").orElse(null)
                    if (redirectLocation == null) {
                        throw new IllegalStateException("Failed to obtain redirect from Authentik authorization endpoint. Status: ${authResp.statusCode()}, Body: ${authResp.body()}")
                    }

                    URI redirectUri = URI.create(redirectLocation)
                    String query = redirectUri.getQuery()
                    String code = null
                    if (query != null) {
                        code = query.split("&")
                                .collect { it.split("=") }
                                .find { it.length == 2 && it[0] == "code" }
                                ?.with { URLDecoder.decode(it[1], StandardCharsets.UTF_8) }
                    }
                    if (code == null) {
                        throw new IllegalStateException("Authorization code not found in redirect URL: ${redirectLocation}")
                    }

                    String tokenBody = "grant_type=authorization_code&" +
                            "client_id=${URLEncoder.encode(clientId, StandardCharsets.UTF_8)}&" +
                            "client_secret=${URLEncoder.encode(clientSecret, StandardCharsets.UTF_8)}&" +
                            "redirect_uri=${URLEncoder.encode(defaultRedirectUri, StandardCharsets.UTF_8)}&" +
                            "code=${URLEncoder.encode(code, StandardCharsets.UTF_8)}"
                    JavaHttpRequest tokenReq = JavaHttpRequest.newBuilder()
                            .uri(URI.create("${baseUrl}/application/o/token/"))
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .POST(JavaHttpRequest.BodyPublishers.ofString(tokenBody))
                            .build()
                    JavaHttpResponse<String> tokenResp = authClient.send(tokenReq, JavaHttpResponse.BodyHandlers.ofString())

                    Map<String, Object> tokenJson = JSONObjectUtils.parse(tokenResp.body())
                    return [
                            idToken    : tokenJson.get("id_token") as String,
                            accessToken: tokenJson.get("access_token") as String
                    ]
                }
    }

    OAuthLoginResult executeBrowserOAuthLogin(int serverPort, String username, String password = "KaijuCommunity2026!") {
        Map<String, String> cookies = [:]
        CookieHandler handler = createCookieJar(cookies)
        // Uses Java's HttpClient instead of Micronaut's; see class Javadoc.
        JavaHttpClient browser = JavaHttpClient.newBuilder()
                .version(JavaHttpClient.Version.HTTP_1_1)
                .followRedirects(JavaHttpClient.Redirect.NEVER)
                .cookieHandler(handler)
                .connectTimeout(Duration.ofSeconds(5))
                .build()

        loginUserToAuthentik(handler, username, password)

        JavaHttpRequest loginReq = JavaHttpRequest.newBuilder()
                .uri(URI.create("http://localhost:${serverPort}/oauth/login/authentik"))
                .GET()
                .build()
        JavaHttpResponse<String> loginResp = browser.send(loginReq, JavaHttpResponse.BodyHandlers.ofString())

        Map<String, String> loginCookies = new LinkedHashMap<>(cookies)

        String authorizeUrl = loginResp.headers().firstValue("Location").orElse(null)
        if (authorizeUrl == null) {
            throw new IllegalStateException("No Location header in login response: ${loginResp.statusCode()}")
        }

        JavaHttpRequest authReq = JavaHttpRequest.newBuilder()
                .uri(URI.create(authorizeUrl))
                .GET()
                .build()
        JavaHttpResponse<String> authResp = browser.send(authReq, JavaHttpResponse.BodyHandlers.ofString())

        String callbackUrl = authResp.headers().firstValue("Location").orElse(null)
        if (callbackUrl == null) {
            throw new IllegalStateException("No Location header in auth response: ${authResp.statusCode()}")
        }

        JavaHttpRequest callbackReq = JavaHttpRequest.newBuilder()
                .uri(URI.create(callbackUrl))
                .GET()
                .build()
        JavaHttpResponse<String> callbackResp = browser.send(callbackReq, JavaHttpResponse.BodyHandlers.ofString())

        List<String> loginSetCookieHeaders = loginResp.headers().allValues(HEADER_SET_COOKIE)
        List<String> callbackSetCookieHeaders = callbackResp.headers().allValues(HEADER_SET_COOKIE)

        return new OAuthLoginResult(
                loginResp.statusCode(),
                authorizeUrl,
                loginCookies,
                loginSetCookieHeaders,
                authResp.statusCode(),
                callbackUrl,
                callbackResp.statusCode(),
                callbackResp.headers().firstValue("Location").orElse(null),
                cookies,
                callbackSetCookieHeaders,
                browser
        )
    }

    Integer createTempUser(String email, String name, String groupName, String password = "KaijuCommunity2026!") {
        Map<String, String> cookies = [:]
        return createAdminClient(cookies).withCloseable { adminClient ->
            String encodedGroup = URLEncoder.encode(groupName, StandardCharsets.UTF_8)
            JavaHttpResponse<String> groupResp = sendAdminApi(adminClient, cookies, "GET", "/api/v3/core/groups/?name=${encodedGroup}")
            if (groupResp.statusCode() != 200) {
                throw new IllegalStateException("Failed to look up Authentik group '${groupName}': ${groupResp.statusCode()}")
            }
            Map<String, Object> groupJson = JSONObjectUtils.parse(groupResp.body())
            List results = groupJson.get("results") as List
            if (!results) {
                throw new IllegalStateException("Authentik group not found: ${groupName}")
            }
            String groupPk = (results[0] as Map).get("pk") as String

            Map<String, Object> userPayload = [
                    username : email,
                    name     : name,
                    email    : email,
                    is_active: true,
                    groups   : [groupPk]
            ]
            JavaHttpResponse<String> createResp = sendAdminApi(adminClient, cookies, "POST", "/api/v3/core/users/", userPayload)
            if (createResp.statusCode() != 201) {
                throw new IllegalStateException("Failed to create temporary Authentik user '${email}': ${createResp.statusCode()} ${createResp.body()}")
            }
            Integer userPk = (JSONObjectUtils.parse(createResp.body()).get("pk") as Number).intValue()

            JavaHttpResponse<String> pwResp = sendAdminApi(adminClient, cookies, "POST", "/api/v3/core/users/${userPk}/set_password/", [password: password])
            if (pwResp.statusCode() != 204) {
                sendAdminApi(adminClient, cookies, "DELETE", "/api/v3/core/users/${userPk}/")
                throw new IllegalStateException("Failed to set password for temporary Authentik user '${email}': ${pwResp.statusCode()}")
            }
            return userPk
        }
    }

    void deleteTempUser(Integer userPk) {
        if (userPk == null) {
            return
        }
        Map<String, String> cookies = [:]
        createAdminClient(cookies).withCloseable { adminClient ->
            JavaHttpResponse<String> deleteResp = sendAdminApi(adminClient, cookies, "DELETE", "/api/v3/core/users/${userPk}/")
            if (deleteResp.statusCode() != 204 && deleteResp.statusCode() != 404) {
                throw new IllegalStateException("Failed to delete temporary Authentik user ${userPk}: ${deleteResp.statusCode()} ${deleteResp.body()}")
            }
        }
    }

    private JavaHttpClient createAdminClient(Map<String, String> cookies) {
        CookieHandler handler = createCookieJar(cookies)
        loginUserToAuthentik(handler, "sarah.admin1@kaiju.local")
        // Uses Java's HttpClient instead of Micronaut's; see class Javadoc.
        return JavaHttpClient.newBuilder()
                .version(JavaHttpClient.Version.HTTP_1_1)
                .followRedirects(JavaHttpClient.Redirect.NORMAL)
                .cookieHandler(handler)
                .connectTimeout(Duration.ofSeconds(5))
                .build()
    }

    private JavaHttpResponse<String> sendAdminApi(
            JavaHttpClient adminClient,
            Map<String, String> cookies,
            String method,
            String path,
            Map<String, Object> payload = null
    ) {
        JavaHttpRequest.Builder builder = JavaHttpRequest.newBuilder()
                .uri(URI.create("${baseUrl}${path}"))
                .timeout(Duration.ofSeconds(10))
        String csrf = cookies.get("authentik_csrf")
        if (csrf != null) {
            builder.header("X-authentik-CSRF", csrf)
        }
        if (payload != null) {
            builder.header("Content-Type", "application/json")
            builder.method(method, JavaHttpRequest.BodyPublishers.ofString(JSONObjectUtils.toJSONString(payload)))
        } else {
            builder.method(method, JavaHttpRequest.BodyPublishers.noBody())
        }
        return adminClient.send(builder.build(), JavaHttpResponse.BodyHandlers.ofString())
    }

    static class OAuthLoginResult {
        final int loginStatus
        final String authorizeUrl
        final Map<String, String> loginCookies
        final List<String> loginSetCookieHeaders
        final int authStatus
        final String callbackUrl
        final int callbackStatus
        final String location
        final Map<String, String> cookies
        final List<String> callbackSetCookieHeaders
        final JavaHttpClient browser

        OAuthLoginResult(
                int loginStatus,
                String authorizeUrl,
                Map<String, String> loginCookies,
                List<String> loginSetCookieHeaders,
                int authStatus,
                String callbackUrl,
                int callbackStatus,
                String location,
                Map<String, String> cookies,
                List<String> callbackSetCookieHeaders,
                JavaHttpClient browser
        ) {
            this.loginStatus = loginStatus
            this.authorizeUrl = authorizeUrl
            this.loginCookies = loginCookies
            this.loginSetCookieHeaders = List.copyOf(loginSetCookieHeaders)
            this.authStatus = authStatus
            this.callbackUrl = callbackUrl
            this.callbackStatus = callbackStatus
            this.location = location
            this.cookies = cookies
            this.callbackSetCookieHeaders = List.copyOf(callbackSetCookieHeaders)
            this.browser = browser
        }

        String findLoginSetCookie(String cookieName) {
            return loginSetCookieHeaders.find { it.startsWith("${cookieName}=") }
        }

        String findCallbackSetCookie(String cookieName) {
            return callbackSetCookieHeaders.find { it.startsWith("${cookieName}=") }
        }

        boolean hasSecurityCookies() {
            return loginCookies.containsKey("OAUTH2_STATE") &&
                    loginCookies.containsKey("OAUTH2_PKCE") &&
                    loginCookies.containsKey("OPENID_NONCE")
        }

        boolean getHasSecurityCookies() {
            return hasSecurityCookies()
        }

        String getJwtCookie() {
            return cookies.get("JWT")
        }

        boolean isRedirected() {
            return callbackStatus == 303 || callbackStatus == 302
        }

        boolean getRedirected() {
            return isRedirected()
        }

        boolean hasJwtCookie() {
            String jwt = getJwtCookie()
            return jwt != null && !jwt.isBlank()
        }

        boolean getHasJwtCookie() {
            return hasJwtCookie()
        }

        JavaHttpClient authenticatedClient() {
            return browser
        }

        HttpRequest<?> applyJwtCookie(HttpRequest<?> request) {
            String jwt = getJwtCookie()
            if (jwt != null) {
                return request.cookie(Cookie.of("JWT", jwt))
            }
            return request
        }
    }
}

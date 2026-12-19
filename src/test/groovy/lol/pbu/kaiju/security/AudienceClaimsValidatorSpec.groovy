package lol.pbu.kaiju.security

import io.micronaut.context.env.yaml.YamlPropertySourceLoader
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.security.oauth2.configuration.OauthClientConfiguration
import io.micronaut.security.token.Claims
import io.micronaut.security.token.MapClaims
import io.micronaut.security.token.bearer.BearerTokenConfiguration
import io.micronaut.security.token.bearer.BearerTokenConfigurationProperties
import spock.lang.Specification
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path

class AudienceClaimsValidatorSpec extends Specification {

    private OauthClientConfiguration clientConfig(String clientId) {
        OauthClientConfiguration config = Stub(OauthClientConfiguration)
        config.getClientId() >> clientId
        return config
    }

    private AudienceClaimsValidator validator(
            String apiAudience,
            List<OauthClientConfiguration> clients = [clientConfig("kaiju-client")],
            String fallbackClientId = "kaiju-client",
            BearerTokenConfiguration bearerTokenConfiguration = new BearerTokenConfigurationProperties()
    ) {
        return new AudienceClaimsValidator(
                new SecurityProperties(apiAudience, false),
                clients,
                bearerTokenConfiguration,
                fallbackClientId
        )
    }

    private static Claims claimsOf(Map<String, Object> entries) {
        return new MapClaims(entries)
    }

    private static HttpRequest<?> bearerRequest(String headerValue = "Bearer token-value") {
        return HttpRequest.GET("/users/me").header(HttpHeaders.AUTHORIZATION, headerValue)
    }

    @Unroll
    def "resolves effective apiAudience='#effectiveAud' when configured='#configuredApiAud' and accepts Bearer aud=#audValue"() {
        given:
        AudienceClaimsValidator v = validator(configuredApiAud, [clientConfig("kaiju-client")], "kaiju-client")
        Claims matchingClaims = claimsOf([(Claims.AUDIENCE): audValue])
        Claims wrongClaims = claimsOf([(Claims.AUDIENCE): "other-aud"])

        expect:
        verifyAll {
            v.validate(matchingClaims, bearerRequest())
            !v.validate(wrongClaims, bearerRequest())
        }

        where:
        [configuredApiAud, audValue] << [
                [null, "", "   "],
                ["kaiju-client", ["kaiju-client"], ["kaiju-client", "other-service"]]
        ].combinations()
        effectiveAud = "kaiju-client"
    }

    @Unroll
    def "trims configured apiAudience '#configuredApiAud' and validates Bearer aud=#audValue -> #expected"() {
        given:
        AudienceClaimsValidator v = validator(configuredApiAud)

        expect:
        v.validate(claimsOf([(Claims.AUDIENCE): audValue]), bearerRequest()) == expected

        where:
        configuredApiAud | audValue                        || expected
        "  kaiju-api  "  | "kaiju-api"                     || true
        "  kaiju-api  "  | ["kaiju-api"]                   || true
        "  kaiju-api  "  | ["kaiju-api", "other-service"]  || true
        "  kaiju-api  "  | ["kaiju-client"]                || false
        "kaiju-api"      | "kaiju-client"                  || false
    }

    @Unroll
    def "handles Authorization header '#headerValue' (expectBearer=#expectBearer) without crashing"() {
        given:
        AudienceClaimsValidator v = validator("kaiju-api")
        HttpRequest<?> request = HttpRequest.GET("/users/me").header(HttpHeaders.AUTHORIZATION, headerValue)
        Claims apiClaims = claimsOf([(Claims.AUDIENCE): ["kaiju-api"]])
        Claims clientClaims = claimsOf([(Claims.AUDIENCE): ["kaiju-client"]])

        expect:
        verifyAll {
            v.validate(apiClaims, request) == expectBearer
            v.validate(clientClaims, request) == !expectBearer
        }

        where:
        headerValue       || expectBearer
        "Bearer abc"      || true
        "bearer abc"      || true
        "BEARER abc"      || true
        "Bearer "         || true
        "Bearer"          || true
        "Basic dXNlcjpw"  || false
    }

    @Unroll
    def "non-Bearer request (#requestDesc) validates client audience aud=#audValue azp=#azpValue -> #expected"() {
        given:
        AudienceClaimsValidator v = validator("kaiju-api")
        Map<String, Object> claimMap = [(Claims.AUDIENCE): audValue]
        if (azpValue != "OMIT") {
            claimMap.put(AudienceClaimsValidator.AUTHORIZED_PARTY, azpValue)
        }
        Claims claims = claimsOf(claimMap)

        expect:
        v.validate(claims, request) == expected

        where:
        [requestDesc, request, audValue, azpValue, expected] << [
                [
                        ["cookie request", HttpRequest.GET("/users/me")],
                        ["callback request", HttpRequest.GET("/oauth/callback/authentik")],
                        ["null request", null]
                ],
                [
                        [aud: "kaiju-client", azp: "OMIT", expected: true],
                        [aud: ["kaiju-client"], azp: "OMIT", expected: true],
                        [aud: "kaiju-client", azp: "kaiju-client", expected: true],
                        [aud: ["kaiju-client"], azp: "kaiju-client", expected: true],
                        [aud: "kaiju-client", azp: "other-client", expected: false],
                        [aud: ["kaiju-client"], azp: "other-client", expected: false],
                        [aud: ["kaiju-client"], azp: "   ", expected: false],
                        [aud: ["kaiju-client"], azp: 123, expected: false],
                        [aud: ["kaiju-client"], azp: ["kaiju-client"], expected: false],
                        [aud: ["kaiju-api"], azp: "OMIT", expected: false],
                        [aud: ["kaiju-client", "other-client"], azp: "kaiju-client", expected: true],
                        [aud: ["kaiju-client", "other-client"], azp: "KAIJU-CLIENT", expected: true],
                        [aud: ["kaiju-client", "other-client"], azp: "OMIT", expected: false],
                        [aud: ["kaiju-client", "other-client"], azp: null, expected: false],
                        [aud: ["kaiju-client", "other-client"], azp: "", expected: false],
                        [aud: ["kaiju-client", "other-client"], azp: "   ", expected: false],
                        [aud: ["kaiju-client", "other-client"], azp: "other-client", expected: false],
                        [aud: ["kaiju-client", "other-client"], azp: 123, expected: false],
                        [aud: ["kaiju-client", "other-client"], azp: ["kaiju-client"], expected: false]
                ]
        ].combinations().collect { reqPair, azpRow ->
            [reqPair[0], reqPair[1], azpRow.aud, azpRow.azp, azpRow.expected]
        }
    }

    @Unroll
    def "treats Authorization Bearer header as non-Bearer when bearerTokenConfiguration is #scenario"() {
        given:
        AudienceClaimsValidator v = validator("kaiju-api", [clientConfig("kaiju-client")], "kaiju-client", bearerConfig)

        expect:
        verifyAll {
            !v.validate(claimsOf([(Claims.AUDIENCE): ["kaiju-api"]]), bearerRequest())
            v.validate(claimsOf([(Claims.AUDIENCE): ["kaiju-client"]]), bearerRequest())
        }

        where:
        scenario   | bearerConfig
        "null"     | null
        "disabled" | new BearerTokenConfigurationProperties(enabled: false)
    }

    def "fails closed on non-Bearer requests when oauthClientConfigurations is empty while still validating Bearer tokens"() {
        given:
        AudienceClaimsValidator v = validator("kaiju-api", [], "kaiju-client")

        expect:
        verifyAll {
            v.validate(claimsOf([(Claims.AUDIENCE): ["kaiju-api"]]), bearerRequest())
            !v.validate(claimsOf([(Claims.AUDIENCE): ["kaiju-client"]]), HttpRequest.GET("/users/me"))
            !v.validate(claimsOf([(Claims.AUDIENCE): ["kaiju-api"]]), null)
        }
    }

    def "fails closed on Bearer requests when both apiAudience and fallback clientId are blank"() {
        given:
        AudienceClaimsValidator v = validator("   ", [], "  ")

        expect:
        !v.validate(claimsOf([(Claims.AUDIENCE): ["kaiju-client"]]), bearerRequest())
    }

    @Unroll
    def "rejects malformed aud claim (#audScenario) for #requestDesc"() {
        given:
        AudienceClaimsValidator v = validator("kaiju-api")
        Claims claims = audMode == "MISSING"
                ? claimsOf([:])
                : claimsOf([(Claims.AUDIENCE): audValue])

        expect:
        !v.validate(claims, request)

        where:
        [requestPair, audPair] << [
                [
                        ["Bearer request", HttpRequest.GET("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer token")],
                        ["cookie request", HttpRequest.GET("/users/me")],
                        ["null request", null]
                ],
                [
                        ["missing", "MISSING", null],
                        ["null", "PRESENT", null],
                        ["empty list", "PRESENT", []],
                        ["empty string", "PRESENT", ""],
                        ["blank string", "PRESENT", "   "],
                        ["integer", "PRESENT", 12345],
                        ["mixed api array with int", "PRESENT", ["kaiju-api", 123]],
                        ["mixed api array with null", "PRESENT", [null, "kaiju-api"]],
                        ["mixed api array with blank", "PRESENT", ["kaiju-api", ""]],
                        ["mixed client array with int", "PRESENT", ["kaiju-client", 123]],
                        ["mixed client array with null", "PRESENT", [null, "kaiju-client"]]
                ]
        ].combinations()
        requestDesc = requestPair[0]
        request = requestPair[1]
        audScenario = audPair[0]
        audMode = audPair[1]
        audValue = audPair[2]
    }

    def "application.yml sets fail-closed defaults for security properties and disables openid-idtoken validator"() {
        given:
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader()
        Map<String, Object> props
        Files.newInputStream(Path.of("src/main/resources/application.yml")).withCloseable { stream ->
            props = loader.read("application", stream)
        }

        expect:
        verifyAll(props) {
            get("kaiju.security.allow-idp-elevated-roles") == '${KAIJU_ALLOW_IDP_ELEVATED_ROLES:false}'
            get("kaiju.security.api-audience") == '${OAUTH_API_AUDIENCE:}'
            get("micronaut.security.token.jwt.claims-validators.openid-idtoken") == false
            !containsKey("micronaut.security.token.jwt.claims-validators.audience")
        }
    }
}

package lol.pbu.kaiju.config

import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import spock.lang.Unroll

@MicronautTest(transactional = false)
class SecurityHeadersFilterSpec extends BaseControllerSpec {

    @Unroll
    def "response headers protect #path with strict CSP and browser headers"(String path, String acceptType) {
        when: "an anonymous visitor requests #path"
        HttpResponse<String> response = client.exchange(
                HttpRequest.GET(path).accept(acceptType),
                String
        )
        String csp = response.header("Content-Security-Policy")
        Map<String, String> directives = cspDirectives(csp)

        then: "security headers and CSP directives meet safety rules"
        verifyAll {
            response.status == HttpStatus.OK
            csp != null
            !csp.isBlank()
            directives["script-src"] != null
            !directives["script-src"].contains("'unsafe-inline'")
            directives["script-src"].contains("https://unpkg.com/leaflet@1.9.4/dist/leaflet.js")
            directives["img-src"] != null
            directives["img-src"].contains("https://unpkg.com/leaflet@1.9.4/dist/images/")
            response.header("X-Content-Type-Options") == "nosniff"
            response.header("X-Frame-Options") == "DENY"
            response.header(HttpHeaders.CACHE_CONTROL) != "no-store"
        }

        where:
        path               | acceptType
        "/"                | MediaType.TEXT_HTML
        "/projects"        | MediaType.TEXT_HTML
        "/js/projects.js"  | MediaType.ALL
    }

    @Unroll
    def "guest manage route #method #path sets Cache-Control no-store even on error responses"() {
        given: "a request without a management token"
        HttpRequest<?> request = method == HttpMethod.GET
                ? HttpRequest.GET(path)
                : HttpRequest.POST(path, null)

        when: "the guest manage endpoint rejects the request"
        client.exchange(request, String)

        then: "400 BAD_REQUEST includes Cache-Control no-store and browser security headers"
        def ex = thrown(HttpClientResponseException)
        verifyAll(ex.response) {
            status == HttpStatus.BAD_REQUEST
            header(HttpHeaders.CACHE_CONTROL) == "no-store"
            header("X-Content-Type-Options") == "nosniff"
            header("X-Frame-Options") == "DENY"
        }

        where:
        method          | path
        HttpMethod.GET  | "/signups/manage"
        HttpMethod.POST | "/signups/manage"
        HttpMethod.POST | "/signups/manage/"
        HttpMethod.POST | "/signups/manage/cancel"
    }

    @Unroll
    def "resend link route #path sets Cache-Control no-store on #expectedStatus"() {
        given: "a resend link request with #label"
        HttpRequest<?> request = HttpRequest.POST(path, payload)

        when: "sending the request"
        client.exchange(request, String)

        then: "expected error status includes Cache-Control no-store and browser security headers"
        def ex = thrown(HttpClientResponseException)
        verifyAll(ex.response) {
            status == expectedStatus
            header(HttpHeaders.CACHE_CONTROL) == "no-store"
            header("X-Content-Type-Options") == "nosniff"
            header("X-Frame-Options") == "DENY"
        }

        where:
        label                    | path                                                   | payload                        | expectedStatus
        "invalid email"          | "/shifts/${UUID.randomUUID()}/signups/resend-link"     | [email: "not-an-email"]        | HttpStatus.BAD_REQUEST
        "invalid email slash"    | "/shifts/${UUID.randomUUID()}/signups/resend-link/"    | [email: "   "]                 | HttpStatus.BAD_REQUEST
        "notifications disabled" | "/shifts/${UUID.randomUUID()}/signups/resend-link"     | [email: "guest@example.com"]   | HttpStatus.SERVICE_UNAVAILABLE
        "disabled with slash"    | "/shifts/${UUID.randomUUID()}/signups/resend-link/"    | [email: "guest@example.com"]   | HttpStatus.SERVICE_UNAVAILABLE
    }

    private static Map<String, String> cspDirectives(String csp) {
        if (!csp) {
            return [:]
        }
        csp.split(";").collectEntries { String part ->
            String trimmed = part.trim()
            if (!trimmed) {
                return [:]
            }
            String[] tokens = trimmed.split(/\s+/, 2)
            [(tokens[0]): tokens.length > 1 ? tokens[1] : ""]
        }
    }
}

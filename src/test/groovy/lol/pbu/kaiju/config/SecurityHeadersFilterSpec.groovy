package lol.pbu.kaiju.config

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import lol.pbu.kaiju.controller.BaseControllerSpec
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
        }

        where:
        path               | acceptType
        "/"                | MediaType.TEXT_HTML
        "/projects"        | MediaType.TEXT_HTML
        "/js/projects.js"  | MediaType.ALL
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

package lol.pbu.kaiju.shared

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import spock.lang.Specification
import spock.lang.Unroll

class PublicUrlsSpec extends Specification {

    private static final String ERROR_MESSAGE = "URL must be a valid public https URL"

    @Unroll
    def "normalizes valid public URLs for #scenario"() {
        when: "normalizing '#rawUrl'"
        String normalized = PublicUrls.normalizeAndValidate(rawUrl, 500, ERROR_MESSAGE)

        then: "the expected normalized URL is returned"
        normalized == expected

        where:
        scenario                     | rawUrl                                                    || expected
        "null value"                 | null                                                      || null
        "blank spaces"               | "   "                                                     || null
        "https with port and query"  | "https://cdn.example.org:8443/path/Logo.png?size=lg&v=2"  || "https://cdn.example.org:8443/path/Logo.png?size=lg&v=2"
        "punycode domain"            | "https://xn--mnchen-3ya.de/logo.png"                      || "https://xn--mnchen-3ya.de/logo.png"
        "trailing dot FQDN"          | "https://example.org./logo.png"                           || "https://example.org./logo.png"
        "uppercase scheme and path"  | "HTTPS://Example.org/Logo.PNG"                            || "https://Example.org/Logo.PNG"
        "padded uppercase https"     | "  HTTPS://Example.org/Logo.PNG  "                        || "https://Example.org/Logo.PNG"
    }

    @Unroll
    def "enforces maxLength boundary for #fieldLabel (#maxLength chars)"() {
        given: "URLs at exact maxLength, one over maxLength, and padded to maxLength + 2"
        String prefix = "https://example.org/"
        String exactUrl = prefix + ("a" * (maxLength - prefix.length()))
        String tooLongUrl = prefix + ("a" * (maxLength + 1 - prefix.length()))
        String paddedExactUrl = " " + exactUrl + " "

        when: "validating exact maxLength and padded URL that trims to maxLength"
        String exactResult = PublicUrls.normalizeAndValidate(exactUrl, maxLength, ERROR_MESSAGE)
        String paddedResult = PublicUrls.normalizeAndValidate(paddedExactUrl, maxLength, ERROR_MESSAGE)

        then: "both pass and return the trimmed exact-length URL"
        verifyAll {
            exactResult == exactUrl
            exactResult.length() == maxLength
            paddedExactUrl.length() == maxLength + 2
            paddedResult == exactUrl
        }

        when: "validating a URL with length maxLength + 1"
        PublicUrls.normalizeAndValidate(tooLongUrl, maxLength, ERROR_MESSAGE)

        then: "400 BAD_REQUEST is thrown with the provided message"
        HttpStatusException ex = thrown()
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message == ERROR_MESSAGE
        }

        where:
        fieldLabel   | maxLength
        "websiteUrl" | 255
        "logoUrl"    | 500
    }

    @Unroll
    def "rejects #badLabel URL for #fieldLabel (#maxLength chars)"() {
        when: "validating '#badUrl' for #fieldLabel"
        PublicUrls.normalizeAndValidate(badUrl, maxLength, ERROR_MESSAGE)

        then: "400 BAD_REQUEST is thrown with the provided message"
        HttpStatusException ex = thrown()
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message == ERROR_MESSAGE
        }

        where:
        [fieldSpec, badSpec] << [
                [
                        [label: "websiteUrl", maxLength: 255],
                        [label: "logoUrl", maxLength: 500]
                ],
                [
                        [label: "plain http scheme", url: "http://example.org/logo.png"],
                        [label: "uppercase http scheme", url: "HTTP://Example.org/Logo.PNG"],
                        [label: "relative path", url: "/logo.png"],
                        [label: "javascript scheme", url: "javascript:alert(1)"],
                        [label: "data scheme", url: "data:image/png;base64,AAAA"],
                        [label: "ftp scheme", url: "ftp://example.org/logo.png"],
                        [label: "userinfo credentials", url: "https://user:pass@example.org/logo.png"],
                        [label: "localhost", url: "https://localhost/logo.png"],
                        [label: "localhost trailing dot", url: "https://localhost./logo.png"],
                        [label: "subdomain localhost", url: "https://sub.localhost/logo.png"],
                        [label: "local domain", url: "https://foo.local/logo.png"],
                        [label: "internal domain", url: "https://app.internal/logo.png"],
                        [label: "single-label host", url: "https://intranet/logo.png"],
                        [label: "loopback IPv4", url: "https://127.0.0.1/logo.png"],
                        [label: "private 10/8 IPv4", url: "https://10.0.0.1/logo.png"],
                        [label: "private 172.16/12 IPv4", url: "https://172.16.0.1/logo.png"],
                        [label: "private 192.168/16 IPv4", url: "https://192.168.1.1/logo.png"],
                        [label: "link-local metadata IPv4", url: "https://169.254.169.254/latest/meta-data/"],
                        [label: "CGNAT IPv4", url: "https://100.64.0.1/logo.png"],
                        [label: "loopback IPv6", url: "https://[::1]/logo.png"],
                        [label: "IPv4-mapped loopback IPv6", url: "https://[::ffff:127.0.0.1]/logo.png"],
                        [label: "ULA IPv6", url: "https://[fc00::1]/logo.png"],
                        [label: "malformed URI", url: "https://bad host.org/logo.png"]
                ]
        ].combinations()
        fieldLabel = fieldSpec.label
        maxLength = fieldSpec.maxLength
        badLabel = badSpec.label
        badUrl = badSpec.url
    }
}

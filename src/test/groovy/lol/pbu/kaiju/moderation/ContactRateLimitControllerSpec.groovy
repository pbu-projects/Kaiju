package lol.pbu.kaiju.moderation

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.shared.RateLimitError

@Property(name = "kaiju.moderation.contact-rate-limit.max-requests", value = "2")
@Property(name = "kaiju.moderation.contact-rate-limit.window-seconds", value = "60")
@MicronautTest(transactional = false)
class ContactRateLimitControllerSpec extends BaseControllerSpec {

    @Inject
    ContactRateLimitFilter contactRateLimitFilter

    def setup() {
        contactRateLimitFilter.reset()
    }

    def "GET /contact allows requests within limit and returns 429 with Retry-After once exceeded"() {
        when: "sending two requests within the limit"
        HttpResponse<ContactRoute> first = client.exchange(HttpRequest.GET("/contact"), ContactRoute)
        HttpResponse<ContactRoute> second = client.exchange(HttpRequest.GET("/contact"), ContactRoute)

        then: "both succeed"
        verifyAll {
            first.status == HttpStatus.OK
            second.status == HttpStatus.OK
        }

        when: "sending a third request from the same IP"
        client.exchange(HttpRequest.GET("/contact"), ContactRoute)

        then: "429 Too Many Requests is returned with Retry-After and RateLimitError body"
        HttpClientResponseException ex = thrown()
        String retryAfter = ex.response.header(HttpHeaders.RETRY_AFTER)
        RateLimitError errorBody = ex.response.getBody(RateLimitError).orElse(null)
        verifyAll {
            ex.status == HttpStatus.TOO_MANY_REQUESTS
            retryAfter != null
            Integer.parseInt(retryAfter) >= 1
            errorBody != null
            errorBody.message() == "Too many requests. Please try again later."
        }
    }
}

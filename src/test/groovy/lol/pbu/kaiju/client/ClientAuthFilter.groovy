package lol.pbu.kaiju.client

import io.micronaut.http.HttpHeaders
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.ClientFilter
import io.micronaut.http.annotation.RequestFilter
import jakarta.inject.Singleton

@Singleton
@ClientFilter
class ClientAuthFilter {

    private final ThreadLocal<String> tokenHolder = new ThreadLocal<>()

    void setToken(String token) {
        if (token == null) {
            tokenHolder.remove()
        } else {
            tokenHolder.set(token)
        }
    }

    String getToken() {
        return tokenHolder.get()
    }

    void clear() {
        tokenHolder.remove()
    }

    @RequestFilter
    void filter(MutableHttpRequest<?> request) {
        String token = tokenHolder.get()
        if (token != null && !request.getHeaders().contains(HttpHeaders.AUTHORIZATION)) {
            request.bearerAuth(token)
        }
    }
}

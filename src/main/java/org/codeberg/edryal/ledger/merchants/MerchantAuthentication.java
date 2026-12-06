package org.codeberg.edryal.ledger.merchants;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * Gives a controller method the merchant behind the request's {@code Authorization: Bearer <api key>} header. Any
 * controller in any module just declares a {@link Merchant} parameter:
 *
 * <pre>{@code
 * @PostMapping
 * ResponseEntity<PaymentResponse> authorize(Merchant merchant, @Valid @RequestBody AuthorizeRequest request)
 * }</pre>
 *
 * <p>Spring MVC asks each registered {@link HandlerMethodArgumentResolver} which parameters it can fill. This one
 * fills {@code Merchant} parameters, and {@link MerchantWebConfiguration} registers it. Without a valid key the request
 * is answered with {@code 401} before the method runs.
 *
 * <p>Temporary: in M5 this moves into Spring Security.
 */
@Component
class MerchantAuthentication implements HandlerMethodArgumentResolver {

    private static final String BEARER = "Bearer ";

    private final MerchantDirectory merchants;

    MerchantAuthentication(MerchantDirectory merchants) {
        this.merchants = merchants;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == Merchant.class;
    }

    @Override
    public Merchant resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            WebDataBinderFactory binderFactory) {
        return merchant(webRequest.getHeader(HttpHeaders.AUTHORIZATION));
    }

    /** @throws UnauthenticatedException if the header is missing, isn't a bearer token or the key is unknown */
    Merchant merchant(String authorizationHeader) {
        // The scheme name is case-insensitive (RFC 9110), so "bearer" works too.
        boolean isBearer = authorizationHeader != null
                && authorizationHeader.regionMatches(true, 0, BEARER, 0, BEARER.length());
        if (!isBearer) {
            throw new UnauthenticatedException();
        }
        String apiKey = authorizationHeader.substring(BEARER.length()).trim();
        return merchants.findByApiKey(apiKey).orElseThrow(UnauthenticatedException::new);
    }
}

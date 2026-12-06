package org.codeberg.edryal.ledger.merchants;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers {@link MerchantAuthentication}, so controllers in every module can take a {@link Merchant} parameter. */
@Configuration
class MerchantWebConfiguration implements WebMvcConfigurer {

    private final MerchantAuthentication merchantAuthentication;

    MerchantWebConfiguration(MerchantAuthentication merchantAuthentication) {
        this.merchantAuthentication = merchantAuthentication;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(merchantAuthentication);
    }
}

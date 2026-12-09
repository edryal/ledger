package org.codeberg.edryal.ledger.webhooks;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Decides which URLs the app may call. The merchant chooses the URL but the app makes the request, so without these
 * checks a merchant could make the app call its own internals ({@code localhost}), the company network, or a cloud
 * metadata service ({@code 169.254.169.254}). That attack is called server-side request forgery (SSRF).
 *
 * <p>Only {@code https} URLs whose host resolves to public addresses are allowed. The host is resolved again before
 * every delivery, because DNS answers can change. A host that answers differently between that check and the
 * connection (DNS rebinding) is not caught.
 *
 * <p>{@code ledger.webhooks.allow-private-urls=true} also allows {@code http} and private addresses. Tests and the
 * demo use it to receive webhooks on {@code localhost}.
 */
@Component
class WebhookUrlPolicy {

    private final boolean allowPrivateUrls;

    WebhookUrlPolicy(@Value("${ledger.webhooks.allow-private-urls:false}") boolean allowPrivateUrls) {
        this.allowPrivateUrls = allowPrivateUrls;
    }

    /**
     * Parses and checks a URL given by a merchant.
     *
     * @throws InvalidWebhookUrlException if it's malformed, not allowed, or its host doesn't resolve
     */
    URI parse(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new InvalidWebhookUrlException("not a valid URL");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        boolean schemeAllowed = scheme.equals("https") || (allowPrivateUrls && scheme.equals("http"));
        if (!schemeAllowed) {
            throw new InvalidWebhookUrlException("the URL must start with https://");
        }
        if (uri.getHost() == null) {
            throw new InvalidWebhookUrlException("the URL has no host");
        }
        if (uri.getRawUserInfo() != null) {
            throw new InvalidWebhookUrlException("the URL must not contain a user name or password");
        }
        if (uri.getRawFragment() != null) {
            throw new InvalidWebhookUrlException("the URL must not contain a fragment (#...)");
        }

        checkHost(uri);
        return uri;
    }

    /**
     * Resolves the URL's host and checks every address it resolves to.
     *
     * @throws InvalidWebhookUrlException if the host doesn't resolve or an address isn't public
     */
    void checkHost(URI url) {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(url.getHost());
        } catch (UnknownHostException e) {
            throw new InvalidWebhookUrlException("the host %s can't be resolved".formatted(url.getHost()));
        }

        if (allowPrivateUrls) {
            return;
        }

        for (InetAddress address : addresses) {
            if (!isPublic(address)) {
                throw new InvalidWebhookUrlException(
                        "the host %s resolves to %s, which is not a public address"
                                .formatted(url.getHost(), address.getHostAddress()));
            }
        }
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }

        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            int first = bytes[0] & 0xFF;
            int second = bytes[1] & 0xFF;
            boolean thisNetwork = first == 0;
            boolean sharedAddressSpace = first == 100 && second >= 64 && second <= 127;
            boolean broadcast = first == 255;
            return !thisNetwork && !sharedAddressSpace && !broadcast;
        }
        if (address instanceof Inet6Address) {
            // fc00::/7, unique local addresses, the IPv6 version of 10.0.0.0/8.
            boolean uniqueLocal = (bytes[0] & 0xFE) == 0xFC;
            return !uniqueLocal;
        }
        return true;
    }
}

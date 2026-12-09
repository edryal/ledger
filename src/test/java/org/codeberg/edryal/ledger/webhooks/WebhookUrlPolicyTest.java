package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.URI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which URLs the app may call. Literal IP addresses need no DNS, so these tests run offline. */
class WebhookUrlPolicyTest {

    private final WebhookUrlPolicy strict = new WebhookUrlPolicy(false);
    private final WebhookUrlPolicy local = new WebhookUrlPolicy(true);

    @ParameterizedTest
    @ValueSource(
            strings = { "https://93.184.215.14/hooks", "https://93.184.215.14:8443/a/b?x=1",
                    "HTTPS://93.184.215.14/hooks", "https://[2606:2800:21f:cb07:6820:80da:af6b:8b2c]/hooks" })
    void httpsToAPublicAddressIsAllowed(String url) {
        assertThat(strict.parse(url)).isEqualTo(URI.create(url));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            http://93.184.215.14/hooks          | the URL must start with https://
            ftp://93.184.215.14/hooks           | the URL must start with https://
            /hooks                              | the URL must start with https://
            93.184.215.14/hooks                 | the URL must start with https://
            https:hooks                         | the URL has no host
            https://user:pw@93.184.215.14/hooks | the URL must not contain a user name or password
            https://93.184.215.14/hooks#part    | the URL must not contain a fragment (#...)
            https://93.184.215.14/a b           | not a valid URL
            """)
    void malformedOrInsecureUrlsAreRefused(String url, String reason) {
        assertThatThrownBy(() -> strict.parse(url)).isInstanceOf(InvalidWebhookUrlException.class).hasMessage(reason);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            https://127.0.0.1/hooks                | 127.0.0.1
            https://10.1.2.3/hooks                 | 10.1.2.3
            https://172.16.0.1/hooks               | 172.16.0.1
            https://172.31.255.255/hooks           | 172.31.255.255
            https://192.168.1.1/hooks              | 192.168.1.1
            https://169.254.169.254/latest         | 169.254.169.254
            https://0.0.0.0/hooks                  | 0.0.0.0
            https://100.64.0.1/hooks               | 100.64.0.1
            https://255.255.255.255/hooks          | 255.255.255.255
            https://224.0.0.1/hooks                | 224.0.0.1
            https://[::1]/hooks                    | 0:0:0:0:0:0:0:1
            https://[fe80::1]/hooks                | fe80:0:0:0:0:0:0:1
            https://[fc00::1]/hooks                | fc00:0:0:0:0:0:0:1
            https://[fd12:3456::1]/hooks           | fd12:3456:0:0:0:0:0:1
            https://[::ffff:127.0.0.1]/hooks       | 127.0.0.1
            """)
    void privateAddressesAreRefused(String url, String address) {
        String host = URI.create(url).getHost();

        assertThatThrownBy(() -> strict.parse(url)).isInstanceOf(InvalidWebhookUrlException.class)
                .hasMessage("the host %s resolves to %s, which is not a public address", host, address);
    }

    @Test
    void localhostIsRefusedByName() {
        assertThatThrownBy(() -> strict.parse("https://localhost/hooks")).isInstanceOf(InvalidWebhookUrlException.class)
                .hasMessageStartingWith("the host localhost resolves to ")
                .hasMessageEndingWith(", which is not a public address");
    }

    // .invalid is reserved and never resolves (RFC 2606).
    @Test
    void aHostThatDoesNotResolveIsRefused() {
        assertThatThrownBy(() -> strict.parse("https://hooks.example.invalid/"))
                .isInstanceOf(InvalidWebhookUrlException.class)
                .hasMessage("the host hooks.example.invalid can't be resolved");
    }

    @ParameterizedTest
    @ValueSource(
            strings = { "8.8.8.8", "93.184.215.14", "172.32.0.1", "172.15.255.255", "100.63.255.255", "100.128.0.1",
                    "2001:4860:4860::8888" })
    void publicAddresses(String address) throws Exception {
        assertThat(WebhookUrlPolicy.isPublic(InetAddress.getByName(address))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = { "http://localhost:9999/hooks", "http://127.0.0.1:9999/hooks", "https://10.0.0.5/hooks" })
    void allowingPrivateUrlsAllowsHttpAndLocalAddresses(String url) {
        assertThat(local.parse(url)).isEqualTo(URI.create(url));
    }

    @ParameterizedTest
    @ValueSource(strings = { "ftp://127.0.0.1/hooks", "http://user@127.0.0.1/hooks", "http://127.0.0.1/hooks#x" })
    void allowingPrivateUrlsStillRefusesOtherMistakes(String url) {
        assertThatThrownBy(() -> local.parse(url)).isInstanceOf(InvalidWebhookUrlException.class);
    }
}

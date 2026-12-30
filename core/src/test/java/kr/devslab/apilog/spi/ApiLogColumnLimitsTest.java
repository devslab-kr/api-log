package kr.devslab.apilog.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class ApiLogColumnLimitsTest {

    private final ApiLogColumnLimits limits = ApiLogColumnLimits.defaults();

    @Test
    void valuesThatFitAreReturnedUnchanged() {
        String uuid = "123e4567-e89b-12d3-a456-426614174000";
        assertThat(limits.requestId(uuid)).isSameAs(uuid);
        assertThat(limits.endpoint("/charges")).isEqualTo("/charges");
        assertThat(limits.endpoint("x".repeat(255))).hasSize(255);
    }

    @Test
    void nullStaysNull() {
        assertThat(limits.requestId(null)).isNull();
        assertThat(limits.endpoint(null)).isNull();
    }

    @Test
    void longValuesAreCutToTheColumnWidth() {
        assertThat(limits.requestId("r".repeat(60))).isEqualTo("r".repeat(36));
        assertThat(limits.endpoint("e".repeat(400))).isEqualTo("e".repeat(255));
    }

    @Test
    void cutNeverSplitsASurrogatePair() {
        // 254 ASCII chars, then a character outside the BMP (two UTF-16 units)
        // straddling the limit.
        String endpoint = "e".repeat(254) + "\uD83C\uDF89" + "tail";

        String cut = limits.endpoint(endpoint);

        assertThat(cut).isEqualTo("e".repeat(254));
    }

    // ------------------------------------------------------------------ //
    // Limits other than the bundled DDL's                                  //
    // ------------------------------------------------------------------ //

    @Test
    void defaultsAreTheWidthsOfTheBundledDdl() {
        assertThat(limits.requestIdMaxLength()).isEqualTo(36);
        assertThat(limits.endpointMaxLength()).isEqualTo(255);
    }

    @Test
    void widerColumnsKeepValuesTheDefaultsWouldCut() {
        ApiLogColumnLimits wide = new ApiLogColumnLimits(255, 2048);
        String requestId = "order-" + "9".repeat(54);
        String endpoint = "https://api.example.com/search?q=" + "x".repeat(400);

        assertThat(wide.requestId(requestId)).isSameAs(requestId);
        assertThat(wide.endpoint(endpoint)).isSameAs(endpoint);
        // ...and still cut what is longer than the configured width.
        assertThat(wide.requestId("r".repeat(300))).hasSize(255);
    }

    @Test
    void zeroSwitchesTheTruncationOff_perColumn() {
        ApiLogColumnLimits requestIdUnlimited = new ApiLogColumnLimits(ApiLogColumnLimits.UNLIMITED, 255);
        String requestId = "r".repeat(5000);

        assertThat(requestIdUnlimited.requestId(requestId)).isSameAs(requestId);
        // The other column keeps its own limit.
        assertThat(requestIdUnlimited.endpoint("e".repeat(400))).hasSize(255);
    }

    @Test
    void negativeLimitIsRejectedWithThePropertyName() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ApiLogColumnLimits(-1, 255))
                .withMessageContaining("api.log.limits.request-id");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ApiLogColumnLimits(36, -5))
                .withMessageContaining("api.log.limits.endpoint");
    }
}

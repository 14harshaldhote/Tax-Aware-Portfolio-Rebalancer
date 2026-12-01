package com.taxaware.rebalancer.lot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.portfolio.LotMethod;
import java.util.List;
import org.junit.jupiter.api.Test;

class LotSelectorsTest {

    @Test
    void everyLotMethodHasASelector() {
        LotSelectors selectors = new LotSelectors(List.of(new FifoLotSelector(), new HifoLotSelector()));
        for (LotMethod method : LotMethod.values()) {
            assertThat(selectors.forMethod(method).method()).isEqualTo(method);
        }
    }

    @Test
    void aMissingSelectorFailsLoudly() {
        LotSelectors selectors = new LotSelectors(List.of(new FifoLotSelector()));
        assertThatThrownBy(() -> selectors.forMethod(LotMethod.HIFO))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HIFO");
    }
}

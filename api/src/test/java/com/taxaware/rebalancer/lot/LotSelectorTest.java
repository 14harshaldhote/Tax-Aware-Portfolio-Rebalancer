package com.taxaware.rebalancer.lot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.common.BusinessRuleException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The AAPL example from the plan: three lots, price now $190, sell 100 shares.
 * Same trade, very different tax outcome depending on which lot is sold.
 */
class LotSelectorTest {

    private final TaxLot lotA = lot("2022-03-01", "150"); // +$40 per share at $190
    private final TaxLot lotB = lot("2024-01-02", "185"); // +$5
    private final TaxLot lotC = lot("2025-07-01", "210"); // -$20
    private final List<TaxLot> lots = List.of(lotB, lotC, lotA); // deliberately unsorted

    @Test
    void fifoSellsTheOldestLotFirst() {
        List<LotAllocation> picked = new FifoLotSelector().select(lots, new BigDecimal("100"));
        assertThat(picked).extracting(LotAllocation::lot).containsExactly(lotA);
    }

    @Test
    void hifoSellsTheHighestCostLotFirst() {
        List<LotAllocation> picked = new HifoLotSelector().select(lots, new BigDecimal("100"));
        assertThat(picked).extracting(LotAllocation::lot).containsExactly(lotC);
    }

    @Test
    void aSaleCanSpanSeveralLots() {
        List<LotAllocation> picked = new HifoLotSelector().select(lots, new BigDecimal("150"));
        assertThat(picked).extracting(LotAllocation::lot).containsExactly(lotC, lotB);
        assertThat(picked).extracting(LotAllocation::quantity)
                .containsExactly(new BigDecimal("100"), new BigDecimal("50"));
    }

    @Test
    void hifoRealisesALossWhereFifoRealisesAGain() {
        BigDecimal price = new BigDecimal("190");
        BigDecimal fifo = realised(new FifoLotSelector().select(lots, new BigDecimal("100")), price);
        BigDecimal hifo = realised(new HifoLotSelector().select(lots, new BigDecimal("100")), price);
        assertThat(fifo).isEqualByComparingTo("4000");
        assertThat(hifo).isEqualByComparingTo("-2000");
    }

    @Test
    void cannotSellMoreThanIsHeld() {
        assertThatThrownBy(() -> new FifoLotSelector().select(lots, new BigDecimal("300.000001")))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("only 300");
    }

    @Test
    void quantityMustBePositive() {
        assertThatThrownBy(() -> new HifoLotSelector().select(lots, BigDecimal.ZERO))
                .isInstanceOf(BusinessRuleException.class);
    }

    private static BigDecimal realised(List<LotAllocation> picks, BigDecimal price) {
        return picks.stream()
                .map(a -> price.subtract(a.lot().getCostBasisPerShare()).multiply(a.quantity()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static TaxLot lot(String acquired, String basis) {
        return new TaxLot(1L, null, LocalDate.parse(acquired), new BigDecimal("100"), new BigDecimal(basis));
    }
}

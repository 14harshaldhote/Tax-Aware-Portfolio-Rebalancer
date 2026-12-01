package com.taxaware.rebalancer.lot;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;

/**
 * Rules every lot selector must keep, checked against a thousand random sets of lots each.
 * The example-based {@link LotSelectorTest} shows the behaviour; this shows it can't be broken.
 */
class LotSelectorPropertiesTest {

    private static final BigDecimal PRICE = new BigDecimal("100");

    @Property
    void allocationsAddUpToTheQuantitySold(@ForAll("lots") List<TaxLot> lots, @ForAll @IntRange(min = 1, max = 100) int pct) {
        BigDecimal qty = sellable(lots, pct);
        for (LotSelector selector : selectors()) {
            List<LotAllocation> picked = selector.select(lots, qty);
            BigDecimal total = picked.stream().map(LotAllocation::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(total).isEqualByComparingTo(qty);
        }
    }

    @Property
    void noLotIsOverdrawnOrUsedTwice(@ForAll("lots") List<TaxLot> lots, @ForAll @IntRange(min = 1, max = 100) int pct) {
        BigDecimal qty = sellable(lots, pct);
        for (LotSelector selector : selectors()) {
            List<LotAllocation> picked = selector.select(lots, qty);
            assertThat(picked).extracting(LotAllocation::lot).doesNotHaveDuplicates();
            for (LotAllocation a : picked) {
                assertThat(a.quantity()).isPositive();
                assertThat(a.quantity()).isLessThanOrEqualTo(a.lot().getOpenQty());
            }
        }
    }

    @Property
    void onlyTheLastLotIsPartlyUsed(@ForAll("lots") List<TaxLot> lots, @ForAll @IntRange(min = 1, max = 100) int pct) {
        BigDecimal qty = sellable(lots, pct);
        for (LotSelector selector : selectors()) {
            List<LotAllocation> picked = selector.select(lots, qty);
            for (int i = 0; i < picked.size() - 1; i++) {
                assertThat(picked.get(i).quantity()).isEqualByComparingTo(picked.get(i).lot().getOpenQty());
            }
        }
    }

    /** Selling the highest-cost shares first can never realise a bigger gain than selling the oldest. */
    @Property
    void hifoNeverRealisesMoreGainThanFifo(@ForAll("lots") List<TaxLot> lots, @ForAll @IntRange(min = 1, max = 100) int pct) {
        BigDecimal qty = sellable(lots, pct);
        BigDecimal hifo = realisedGain(new HifoLotSelector().select(lots, qty));
        BigDecimal fifo = realisedGain(new FifoLotSelector().select(lots, qty));
        assertThat(hifo).isLessThanOrEqualTo(fifo);
    }

    @Provide
    Arbitrary<List<TaxLot>> lots() {
        Arbitrary<LocalDate> date = Arbitraries.integers().between(0, 3650)
                .map(d -> LocalDate.of(2015, 1, 1).plusDays(d));
        Arbitrary<BigDecimal> qty = Arbitraries.integers().between(1, 1000).map(BigDecimal::valueOf);
        Arbitrary<BigDecimal> basis = Arbitraries.integers().between(100, 30000)
                .map(c -> BigDecimal.valueOf(c, 2));
        Arbitrary<TaxLot> lot = Combinators.combine(date, qty, basis)
                .as((d, q, b) -> new TaxLot(1L, null, d, q, b));
        return lot.list().ofMinSize(1).ofMaxSize(12);
    }

    private static List<LotSelector> selectors() {
        return List.of(new FifoLotSelector(), new HifoLotSelector());
    }

    private static BigDecimal sellable(List<TaxLot> lots, int pct) {
        BigDecimal held = lots.stream().map(TaxLot::getOpenQty).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal qty = held.multiply(BigDecimal.valueOf(pct)).divide(BigDecimal.valueOf(100), 0, java.math.RoundingMode.DOWN);
        return qty.signum() == 0 ? BigDecimal.ONE : qty;
    }

    private static BigDecimal realisedGain(List<LotAllocation> picked) {
        List<BigDecimal> parts = new ArrayList<>();
        for (LotAllocation a : picked) {
            parts.add(PRICE.subtract(a.lot().getCostBasisPerShare()).multiply(a.quantity()));
        }
        return parts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}

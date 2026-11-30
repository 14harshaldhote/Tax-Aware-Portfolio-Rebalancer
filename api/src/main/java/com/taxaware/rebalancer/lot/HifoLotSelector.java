package com.taxaware.rebalancer.lot;

import com.taxaware.rebalancer.portfolio.LotMethod;
import java.util.Comparator;
import org.springframework.stereotype.Component;

/**
 * Highest in, first out: the lot with the highest cost basis is sold first, so each share sold
 * realises the smallest gain (or largest loss). Ties go to the older lot.
 */
@Component
public class HifoLotSelector implements LotSelector {

    @Override
    public LotMethod method() {
        return LotMethod.HIFO;
    }

    @Override
    public Comparator<TaxLot> order() {
        return Comparator.comparing(TaxLot::getCostBasisPerShare).reversed()
                .thenComparing(TaxLot::getAcquiredOn)
                .thenComparing(TaxLot::getId, Comparator.nullsLast(Comparator.naturalOrder()));
    }
}

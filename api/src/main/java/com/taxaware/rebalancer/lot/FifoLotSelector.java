package com.taxaware.rebalancer.lot;

import com.taxaware.rebalancer.portfolio.LotMethod;
import java.util.Comparator;
import org.springframework.stereotype.Component;

/** First in, first out: the oldest lot is sold first. */
@Component
public class FifoLotSelector implements LotSelector {

    @Override
    public LotMethod method() {
        return LotMethod.FIFO;
    }

    @Override
    public Comparator<TaxLot> order() {
        return Comparator.comparing(TaxLot::getAcquiredOn)
                .thenComparing(TaxLot::getId, Comparator.nullsLast(Comparator.naturalOrder()));
    }
}

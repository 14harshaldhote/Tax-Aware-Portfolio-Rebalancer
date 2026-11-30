package com.taxaware.rebalancer.lot;

import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.portfolio.LotMethod;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Strategy pattern: decides which lots a sell consumes. Each method is just an ordering of the open
 * lots; the allocation walk is shared. Adding a new method (e.g. "tax-optimal") is one new class.
 */
public interface LotSelector {

    LotMethod method();

    /** Order in which lots are consumed. */
    Comparator<TaxLot> order();

    default List<LotAllocation> select(List<TaxLot> openLots, BigDecimal quantity) {
        if (quantity.signum() <= 0) {
            throw new BusinessRuleException("Quantity to sell must be positive");
        }
        BigDecimal available = openLots.stream().map(TaxLot::getOpenQty).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (available.compareTo(quantity) < 0) {
            throw new BusinessRuleException("Cannot sell " + quantity + " shares; only " + available + " held");
        }
        List<LotAllocation> result = new ArrayList<>();
        BigDecimal remaining = quantity;
        for (TaxLot lot : openLots.stream().filter(TaxLot::isOpen).sorted(order()).toList()) {
            if (remaining.signum() == 0) {
                break;
            }
            BigDecimal take = lot.getOpenQty().min(remaining);
            result.add(new LotAllocation(lot, take));
            remaining = remaining.subtract(take);
        }
        return result;
    }
}

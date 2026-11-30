package com.taxaware.rebalancer.lot;

import com.taxaware.rebalancer.portfolio.LotMethod;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Looks up the selector for a method. Spring injects every {@link LotSelector} bean. */
@Component
public class LotSelectors {

    private final Map<LotMethod, LotSelector> byMethod = new EnumMap<>(LotMethod.class);

    public LotSelectors(List<LotSelector> selectors) {
        selectors.forEach(s -> byMethod.put(s.method(), s));
    }

    public LotSelector forMethod(LotMethod method) {
        LotSelector selector = byMethod.get(method);
        if (selector == null) {
            throw new IllegalStateException("No lot selector for " + method);
        }
        return selector;
    }
}

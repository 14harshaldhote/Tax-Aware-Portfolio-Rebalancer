package com.taxaware.rebalancer.instrument;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A tradable stock. Mapped to the {@code security} table; named Instrument in Java
 * to avoid confusion with Spring Security.
 */
@Entity
@Table(name = "security")
public class Instrument {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String ticker;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String sector;

    @Column(name = "wash_sale_group")
    private String washSaleGroup;

    protected Instrument() {
    }

    public Long getId() { return id; }
    public String getTicker() { return ticker; }
    public String getName() { return name; }
    public String getSector() { return sector; }
    public String getWashSaleGroup() { return washSaleGroup; }
}

package com.taxaware.rebalancer.trade;

/** Why a trade happened. Kept on every trade so reports can split harvesting from rebalancing. */
public enum TradeReason { INITIAL, REBALANCE, HARVEST, REPLACE, TRANSITION, MANUAL }

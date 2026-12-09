package com.rollingstone.inventory.persistence;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.rollingstone.inventory.domain.InventoryBalance;

/**
 * Balance reads under the Hibernate tenant filter (DEV-02 control 1).
 *
 * <p>Implements: WMS §06 "Quantity model"; DEV-02.
 */
public interface InventoryBalanceRepository extends JpaRepository<InventoryBalance, String> {

    List<InventoryBalance> findByWarehouseIdAndSkuOrderByLocationIdAscIdAsc(String warehouseId, String sku);
}

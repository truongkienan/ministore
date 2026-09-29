package com.ministore.address.repository;

import com.ministore.address.domain.Ward;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WardRepository extends JpaRepository<Ward, Integer> {

    List<Ward> findByProvinceCodeOrderByNameAsc(Integer provinceCode);
}

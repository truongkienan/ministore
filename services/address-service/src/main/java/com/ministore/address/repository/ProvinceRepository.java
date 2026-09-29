package com.ministore.address.repository;

import com.ministore.address.domain.Province;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ProvinceRepository extends JpaRepository<Province, Integer> {

    List<Province> findByCountryCodeOrderByNameAsc(String countryCode);
}

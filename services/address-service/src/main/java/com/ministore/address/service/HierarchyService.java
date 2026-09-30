package com.ministore.address.service;

import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.address.repository.CountryRepository;
import com.ministore.address.repository.ProvinceRepository;
import com.ministore.address.repository.WardRepository;
import com.ministore.address.web.dto.CountryResponse;
import com.ministore.address.web.dto.ProvinceResponse;
import com.ministore.address.web.dto.WardResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ministore.address.config.CacheConfig;
import org.springframework.cache.annotation.Cacheable;
import java.util.List;

/**
 * Read-only. Every method returns a complete list rather than a page: a cascading
 * dropdown needs all of its options to render, and the largest response is one
 * province's wards — a few hundred rows. Change Log v4.5.
 */
@Service
@Transactional(readOnly = true)
public class HierarchyService {

    private final CountryRepository countries;
    private final ProvinceRepository provinces;
    private final WardRepository wards;

    public HierarchyService(CountryRepository countries,
                            ProvinceRepository provinces,
                            WardRepository wards) {
        this.countries = countries;
        this.provinces = provinces;
        this.wards = wards;
    }

    public List<CountryResponse> listCountries() {
        return countries.findAllByOrderByNameAsc().stream()
            .map(CountryResponse::from)
            .toList();
    }

    /**
     * 404 when the country does not exist, rather than an empty list. A dropdown
     * that sent a bad code should learn that, not silently render nothing.
     */
    @Cacheable(cacheNames = CacheConfig.PROVINCES, key = "#countryCode")
    public List<ProvinceResponse> listProvinces(String countryCode) {
        if (!countries.existsById(countryCode)) {
            throw new ResourceNotFoundException("Country", countryCode);
        }
        return provinces.findByCountryCodeOrderByNameAsc(countryCode).stream()
            .map(ProvinceResponse::from)
            .toList();
    }

    @Cacheable(cacheNames = CacheConfig.WARDS, key = "#provinceCode")
    public List<WardResponse> listWards(Integer provinceCode) {
        if (!provinces.existsById(provinceCode)) {
            throw new ResourceNotFoundException("Province", provinceCode);
        }
        return wards.findByProvinceCodeOrderByNameAsc(provinceCode).stream()
            .map(WardResponse::from)
            .toList();
    }
}

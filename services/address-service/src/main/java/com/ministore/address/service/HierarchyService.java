package com.ministore.address.service;

import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.address.repository.CountryRepository;
import com.ministore.address.repository.ProvinceRepository;
import com.ministore.address.repository.WardRepository;
import com.ministore.address.web.dto.CountryResponse;
import com.ministore.address.web.dto.ProvinceResponse;
import com.ministore.address.web.dto.WardResponse;
import com.ministore.address.domain.Country;
import com.ministore.address.domain.Province;
import com.ministore.address.domain.Ward;
import com.ministore.address.web.dto.ResolvedWardResponse;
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

    /**
     * Deliberately NOT @Cacheable, unlike the three list methods above.
     *
     * Two reasons. service-communication.md describes this edge as "Addresses
     * are written rarely. Not a hot path", and three primary-key lookups on
     * immutable reference data cost almost nothing. More importantly,
     * CacheConfig still uses GenericJacksonJsonRedisSerializer — the serializer
     * TASK-067 had to replace in catalog because it writes no @class and every
     * cache hit came back as a LinkedHashMap. That is invisible here only
     * because the hierarchy tables are empty. Adding a fourth cache before that
     * is settled would be building on a known crack.
     *
     * Three separate 404s rather than one, so a caller learns which link of the
     * chain is wrong: a ward that does not exist is a different mistake from a
     * ward whose province has been deleted.
     */
    public ResolvedWardResponse resolveWard(Integer wardCode) {
        Ward ward = wards.findById(wardCode)
            .orElseThrow(() -> new ResourceNotFoundException("Ward", wardCode));

        Province province = provinces.findById(ward.getProvinceCode())
            .orElseThrow(() -> new ResourceNotFoundException("Province", ward.getProvinceCode()));

        Country country = countries.findById(province.getCountryCode())
            .orElseThrow(() -> new ResourceNotFoundException("Country", province.getCountryCode()));

        return new ResolvedWardResponse(
            ward.getCode(), ward.getName(),
            province.getCode(), province.getName(),
            country.getCode(), country.getName());
    }
}

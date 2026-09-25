package com.ministore.internalidentity.service;

import com.ministore.internalidentity.repository.PermissionRepository;
import com.ministore.internalidentity.web.dto.PermissionResponse;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class PermissionService {

    private final PermissionRepository permissions;

    public PermissionService(PermissionRepository permissions) {
        this.permissions = permissions;
    }

    @Transactional(readOnly = true)
    public List<PermissionResponse> list() {
        return permissions.findAll(Sort.by("resource", "action")).stream()
            .map(PermissionResponse::from)
            .toList();
    }
}

package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.ObjectCatalog.*;
import com.crm.organization.repository.ObjectCatalogRepository;
import com.crm.organization.repository.ObjectCatalogRepository.Entry;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import com.crm.organization.repository.ObjectCatalogRepository.Appearance;

@Service
@Transactional(readOnly = true)
@EnableConfigurationProperties(ObjectCatalogService.Settings.class)
public class ObjectCatalogService {
    @ConfigurationProperties("crm.objects")
    public record Settings(Map<String, List<BusinessType>> businessTypes) {
        public Settings {
            businessTypes = businessTypes == null ? Map.of() : Map.copyOf(businessTypes);
        }
    }

    private final OrganizationAccess access;
    private final ObjectCatalogRepository repository;
    private final Settings settings;
    private volatile Snapshot cached;

    ObjectCatalogService(OrganizationAccess access, ObjectCatalogRepository repository, Settings settings) {
        this.access = access;
        this.repository = repository;
        this.settings = settings;
    }

    private record Snapshot(List<Entry> entries, Map<String, ObjectMetadata> objects) {}

    private Snapshot catalog(String login) {
        access.requireAdministrator(access.employeeId(login));
        try {
            List<Entry> entries = repository.entries();
            Snapshot current = cached;
            if (current != null && current.entries.equals(entries)) return current;
            return refresh(entries);
        } catch (DataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法读取业务对象元数据", ex);
        }
    }

    private synchronized Snapshot refresh(List<Entry> entries) {
        if (cached == null || !cached.entries.equals(entries)) {
            cached = new Snapshot(List.copyOf(entries), ObjectMetadata.load(repository, entries));
        }
        return cached;
    }

    public List<Node> list(String login, String keyword, SortBy sortBy, Direction sortOrder) {
        var catalog = catalog(login);
        Comparator<Node> order = sortBy == SortBy.code ? Comparator.comparing(Node::code)
                : Comparator.comparing(Node::name);
        if (sortOrder == Direction.DESC) order = order.reversed();
        order = order.thenComparing(Node::code);

        var styles = new HashMap<String,Appearance>();
        repository.appearances().forEach(a -> styles.put(a.code(),a));
        var children = new HashMap<String, List<Node>>();
        var roots = new ArrayList<Info>();
        for (var object : catalog.objects.values()) {
            Info info = object.info();
            if (info.parentCode() == null) {
                roots.add(info);
            } else {
                children.computeIfAbsent(info.parentCode(), key -> new ArrayList<>())
                        .add(node(info,styles.get(info.code()),List.of()));
            }
        }
        var result = new ArrayList<Node>();
        for (Info root : roots) {
            boolean match = root.name().contains(keyword);
            var matches = children.getOrDefault(root.code(), List.of()).stream()
                    .filter(child -> match || child.name().contains(keyword)).sorted(order).toList();
            if (match || !matches.isEmpty()) {
                result.add(node(root,styles.get(root.code()),matches));
            }
        }
        result.sort(order);
        return result;
    }

    private Node node(Info i, Appearance a, List<Node> children) {
        return new Node(i.code(),i.name(),i.objectType(),i.parentCode(),a.icon(),a.iconColor(),a.updatedBy(),a.updatedAt(),children);
    }

    private ObjectMetadata find(String login, String code) {
        var object = catalog(login).objects.get(code);
        if (object == null) throw ApiErrors.notFound("业务对象不存在");
        return object;
    }

    public Info detail(String login, String code) {
        Info i = find(login,code).info();
        var a = repository.appearance(code,false);
        return new Info(i.code(),i.name(),i.objectType(),i.parentCode(),a.icon(),a.iconColor(),i.description(),
                i.developmentStatus(),i.createdBy(),i.createdAt(),a.updatedBy(),a.updatedAt());
    }

    public List<Field> fields(String login, String code) {
        return find(login, code).fields();
    }

    public List<BusinessType> businessTypes(String login, String code) {
        find(login, code);
        return settings.businessTypes.getOrDefault(code, List.of());
    }

    public Relations relations(String login, String code) {
        return find(login, code).relations();
    }
}

package com.crm.organization.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

public final class PermissionGroups {
    private PermissionGroups() {}

    public record Members(@NotNull Set<@NotNull @Positive Long> employeeIds,
                          @NotNull Set<@NotNull @Positive Long> departmentIds,
                          @NotNull Set<@NotNull @Positive Long> roleIds) {}

    public enum Scope { SELF, DEPARTMENT, DEPARTMENT_TREE, COMPANY, CUSTOM, CUSTOM_TREE }
    public static final List<Scope> SCOPES = List.of(Scope.SELF, Scope.DEPARTMENT, Scope.DEPARTMENT_TREE, Scope.COMPANY);
    public enum ScopeKind { VIEW, INDEPENDENT, NONE }

    public record Action(@NotBlank String objectCode, @NotBlank String actionCode,
                         Scope scopeType, Set<@NotNull @Positive Long> departmentIds) {
        public Action {
            if (departmentIds == null) departmentIds = Set.of();
        }
    }

    public static final class Input {
        @NotBlank @Size(max=128) public String name;
        @Pattern(regexp="[a-zA-Z][a-zA-Z0-9_]{0,63}") public String code;
        @Size(max=500) public String description;
        @Positive public Long copyFromGroupId;
        @JsonSetter(nulls=Nulls.FAIL) public Boolean enabled;
        @JsonSetter(nulls=Nulls.FAIL) @Valid public Members members;
        @JsonSetter(nulls=Nulls.FAIL) public Set<@NotBlank String> objectCodes;
        @JsonSetter(nulls=Nulls.FAIL) public List<@NotNull @Valid Action> actions;

        @JsonAnySetter
        public void rejectUnknown(String key, Object value) {
            throw new IllegalArgumentException("不支持的权限组字段");
        }
    }

    public record Config(@NotNull Set<@NotBlank String> objectCodes, @NotNull List<@NotNull @Valid Action> actions) {}
    public record State(String objectCode, String actionCode, boolean checked, boolean locked, String reason) {}
    public record Permissions(long id, long version, Set<String> objectCodes, List<Action> actions, List<State> states, boolean managed) {}
    public enum Operation { GRANT, REVOKE }
    public record Change(@Positive long id, @Positive long version, @NotNull Boolean allowed, Scope scopeType) {
        @JsonAnySetter
        public void rejectUnknown(String key, Object value) { throw new IllegalArgumentException("未知授权字段"); }
    }
    public record Version(@Positive long id, @Positive long version) {}
    public record Batch(@NotNull Operation operation, @NotBlank String objectCode, @NotEmpty Set<@NotBlank String> actionCodes,
                        Scope scopeType, @NotEmpty @Size(max=100) List<@NotNull @Valid Version> groups) {}
    public record MatrixRow(long id, String name, boolean enabled, long version, boolean checked, boolean locked,
                            Scope scopeType, Scope viewScope, Scope actionScope, Set<Long> departmentIds,
                            boolean managed, String reason, List<String> dependentActions) {
        public boolean isAllowed() { return checked; }
    }
    public interface GroupPolicy {
        String systemKey();
        default boolean isManaged() { return "SUPER_ADMIN".equals(systemKey()); }
        default boolean isEditable() { return !isManaged(); }
        default boolean isDeletable() { return systemKey()==null; }
        default boolean isCopyable() { return !isManaged(); }
        default boolean isMembersEditable() { return !isManaged(); }
    }
    public record Summary(long id, String code, String name, boolean enabled, int memberCount, int objectCount,
                          String systemKey) implements GroupPolicy {
    }
    public record Button(String objectCode, String buttonApi, String name, String description, int sortOrder,
                         String permissionObjectCode, String actionCode, String authorizationMode, boolean inherited) {}
    public record Permission(String actionCode, String actionName, int sortOrder, ScopeKind scopeKind,
                             List<Scope> scopeOptions, boolean supportBatch, boolean enabled, boolean requiresView,
                             String reason, List<Button> buttons) {}
    public record Target(String code, String name, List<String> actions, List<Permission> permissions) {}
    public record Ref(String type, long id, String name, boolean active) {}
    public record Detail(long id, String code, String name, String description, boolean enabled,
                         Long createdBy, LocalDateTime createdAt, Long updatedBy, LocalDateTime updatedAt, long version,
                         Members members, Set<String> objectCodes, List<Action> actions, List<Ref> references, String systemKey) implements GroupPolicy {
        public Config config() { return new Config(objectCodes, actions); }
    }
}

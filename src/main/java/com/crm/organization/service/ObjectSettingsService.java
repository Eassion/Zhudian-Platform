package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.PermissionGroups.*;
import com.crm.organization.repository.ObjectCatalogRepository;
import com.crm.organization.repository.ObjectCatalogRepository.Appearance;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class ObjectSettingsService {
    private final ObjectCatalogRepository objects;
    private final ObjectActionCatalog catalog;
    private final PermissionGroupService groups;
    private final OrganizationWrites writes;

    private final Set<String> icons;

    ObjectSettingsService(ObjectCatalogRepository objects, ObjectActionCatalog catalog,
                          PermissionGroupService groups, OrganizationWrites writes,
                          @Value("${crm.objects.icons:}") String configuredIcons) {
        this.icons = iconWhitelist(configuredIcons);
        this.objects = objects;
        this.catalog = catalog;
        this.groups = groups;
        this.writes = writes;
    }

    private static final Set<String> COLORS = Set.of("#13BF83","#1890FF","#FF9138","#FF4D4F","#745BF7");
    // 通用、工程、资金、分析、办公，按前端图标选择器的顺序排列。
    private static final Set<String> DEFAULT_ICONS = Arrays.stream("""
            buildings filter magnifier user-rounded palette case structure file-text file-user target
            ruler-cross-pen folder-tree user-id layers box shield-check users-group-rounded

            buildings-2 signpost-2 crown house city toolbox settings sledgehammer ruler-angular
            users-group-two-rounded streets-map-point delivery garage paint-roller container
            archive-down archive-up

            card card-receive card-send bill-check bill-list bill hand-money wallet-money wad-of-money
            safe-square calculator

            pie-chart-2 database presentation-graph chart-square graph-new-up file-chart
            file-spreadsheet file-search chart-2

            clipboard-text clipboard-check calendar-date folder-open file-pen chat-round-dots flag-2
            map-point-wave bell-bing
            """.strip().split("\\s+"))
            .map(name -> "solar:" + name + "-bold-duotone").collect(Collectors.toUnmodifiableSet());

    private static Set<String> iconWhitelist(String configured) {
        if (configured.isBlank()) return DEFAULT_ICONS;
        var codes = Arrays.stream(configured.split(",", -1)).map(String::strip).toList();
        if (codes.size() != 63 || new HashSet<>(codes).size() != 63 || codes.stream().anyMatch(code ->
                code.length() > 64 || !code.matches("solar:[a-z0-9]+(-[a-z0-9]+)*-bold-duotone"))) {
            throw new IllegalArgumentException("crm.objects.icons 需要 63 个不同的 Solar Bold Duotone 图标编码");
        }
        return Set.copyOf(codes);
    }

    public static class Patch {
        private boolean hasIcon, hasColor;
        private String icon, color;
        @JsonSetter(nulls=Nulls.FAIL) @Size(max=100)
        public List<@NotNull @Valid Change> groupChanges;

        @JsonSetter("icon")
        public void icon(String value) { icon = value; hasIcon = true; }
        @JsonSetter("iconColor")
        public void color(String value) { color = value; hasColor = true; }
        @JsonAnySetter
        public void rejectUnknown(String key, Object value) { throw new IllegalArgumentException("未知设置字段"); }

        void validate(boolean button, String previous, Set<String> icons) {
            if (hasIcon!=hasColor || button && (hasIcon || groupChanges==null))
                throw ApiErrors.badRequest("请检查图标和授权字段");
            if (hasIcon && (icon!=null || color!=null) && (icon==null || color==null || !COLORS.contains(color)
                    || !icon.equals(previous) && !icons.contains(icon)))
                throw ApiErrors.badRequest("不支持的图标或颜色");
        }
    }

    public record Settings(String code, String name, String description, String icon, String iconColor,
                           String permissionObjectCode, String permissionObjectName, boolean inherited,
                           String buttonApi, String authorizationMode, String actionCode, List<Button> buttons,
                           List<MatrixRow> groups, String etag) {}

    @Transactional(readOnly=true)
    public List<Button> buttons(String login, String code) {
        groups.authorize(login);
        objects.appearance(code,false);
        return catalog.buttons(code);
    }

    @Transactional(readOnly=true)
    public Settings get(String login, String code, String api) {
        groups.authorize(login);
        return snapshot(objects.appearance(code,false),api,catalog.load());
    }

    private Settings snapshot(Appearance object, String api, ObjectActionCatalog.Snapshot directory) {
        boolean inherited = object.parentCode()!=null;
        String source = inherited ? object.parentCode() : object.code();
        var button = api==null ? null : catalog.button(object.code(),api);
        if (button!=null && !button.permissionObjectCode().equals(source))
            throw ApiErrors.conflict("按钮与主对象映射不一致");
        String action = button==null ? "VIEW" : button.actionCode();
        var permission = action==null ? null : directory.permission(source,action);
        List<MatrixRow> rows = permission==null ? List.of() :
                groups.rows(directory,source,action,0,Integer.MAX_VALUE);
        if (inherited || rows.stream().anyMatch(row -> !row.enabled())) {
            rows = rows.stream().map(row -> !inherited && row.enabled() ? row :
                    new MatrixRow(row.id(),row.name(),row.enabled(),row.version(),row.checked(),true,
                            row.scopeType(),row.viewScope(),row.actionScope(),row.departmentIds(),row.managed(),
                            inherited ? "继承主对象" : "权限组已停用",row.dependentActions())).toList();
        }
        String etag = "\"" + ObjectActionCatalog.digest(object+"|"+api+"|"+directory.version()+"|"+rows) + "\"";
        return new Settings(object.code(),object.name(),null,object.icon(),object.iconColor(),source,
                directory.targets().get(source).name(),inherited,api,button==null ? "ACTION" : button.authorizationMode(),
                action,permission==null ? List.of() : permission.buttons(),rows,etag);
    }

    public Settings patch(String login, String code, String api, String tag, Patch patch) {
        return writes.runIdentityChange(() -> {
            long actor = groups.authorize(login);
            if (tag==null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED,"缺少 If-Match");
            var object = objects.appearance(code,true);
            var directory = catalog.load();
            var before = snapshot(object,api,directory);
            if (!before.etag().equals(tag))
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"对象或授权已变化");
            patch.validate(api!=null,object.icon(),icons);
            if (before.actionCode()==null || before.inherited() && patch.groupChanges!=null)
                throw ApiErrors.badRequest("继承授权或草稿入口不可修改");
            boolean changed = patch.groupChanges!=null && !patch.groupChanges.isEmpty()
                    && groups.change(actor,directory,code,Set.of(before.actionCode()),patch.groupChanges,true);
            String icon = patch.hasIcon ? patch.icon : object.icon();
            String color = patch.hasIcon ? patch.color : object.iconColor();
            if (!changed && Objects.equals(icon,object.icon()) && Objects.equals(color,object.iconColor())) return before;
            objects.update(code,icon,color,actor);
            return snapshot(objects.appearance(code,false),api,directory);
        });
    }
}

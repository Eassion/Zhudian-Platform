package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.PermissionGroups.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static com.crm.organization.dto.PermissionGroups.SCOPES;

@Service
public class ObjectActionCatalog {
    public static final String HEADER = "X-Object-Catalog-Version";
    private final JdbcClient jdbc;
    private final Map<String,List<Button>> entries = new HashMap<>();
    private final Map<String,List<Button>> actions = new HashMap<>();
    private final String mappingVersion;

    ObjectActionCatalog(JdbcClient jdbc) throws IOException {
        this.jdbc = jdbc;
        String data = new ClassPathResource("db/buttons-v9.tsv").getContentAsString(StandardCharsets.UTF_8).replace("\r","");
        mappingVersion = digest(data);
        for (String line : data.lines().toList()) {
            String[] f = line.split("\t",-1);
            String mode = switch (f[1]) {
                case "draftBox" -> "OWNER";
                case "draftSave" -> "SCENARIO";
                default -> "ACTION";
            };
            var button = new Button(f[0],f[1],f[2],f[3],Integer.parseInt(f[4]),f[5],
                    f[6].equals("-") ? null : f[6],mode,!f[0].equals(f[5]));
            entries.computeIfAbsent(f[0], k -> new ArrayList<>()).add(button);
            actions.computeIfAbsent(f[5]+"/"+f[6], k -> new ArrayList<>()).add(button);
        }
    }

    public List<Button> buttons(String code) { return entries.getOrDefault(code,List.of()); }

    public Button button(String code, String api) {
        return buttons(code).stream().filter(b -> b.buttonApi().equals(api)).findFirst()
                .orElseThrow(() -> ApiErrors.notFound("按钮不存在"));
    }

    // 只有已接入主单范围的查看和有实际处理器的业务操作才能生效。
    static boolean supported(String code, String action) {
        return switch (action) {
            case "VIEW" -> true;
            case "LIST" -> code.equals("expContract3X") || code.equals("paymentApp3X");
            case "DETAIL", "EDIT" -> code.equals("expContract3X");
            default -> false;
        };
    }

    public static String digest(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record Snapshot(Map<String,Target> targets, String version) {
        public Permission permission(String code, String action) {
            Target t = targets.get(code);
            if (t == null) throw ApiErrors.badRequest("仅支持主对象");
            return t.permissions().stream().filter(p -> p.actionCode().equals(action)).findFirst()
                    .orElseThrow(() -> ApiErrors.badRequest("未知操作"));
        }
        public void check(String supplied) {
            if (supplied == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED,"缺少操作目录版本");
            if (!version.equals(supplied)) throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"操作目录已变化");
        }
    }

    public Snapshot load() { return load(null); }

    Snapshot load(String object) {
        var targets = new LinkedHashMap<String,Target>();
        var signature = new StringBuilder(mappingVersion);
        jdbc.sql("""
                SELECT o.code,o.name,p.action_code,p.action_name,p.sort_order,p.scope_kind,p.support_batch,
                    p.config_enabled,p.requires_view,COALESCE(v.config_enabled,0)
                FROM sys_object o LEFT JOIN sys_object_action p ON p.object_code=o.code
                LEFT JOIN sys_object_action v ON v.object_code=o.code AND v.action_code='VIEW'
                WHERE o.parent_code IS NULL AND (:code IS NULL OR o.code=:code) ORDER BY o.name,o.code,p.sort_order,p.action_code
                """).param("code",object).query(r -> {
            String code = r.getString(1), name = r.getString(2), op = r.getString(3);
            var t = targets.computeIfAbsent(code,k -> new Target(code,name,new ArrayList<>(),new ArrayList<>()));
            if (op == null) return;
            boolean requires = r.getBoolean(9);
            String reason = !r.getBoolean(8) ? "操作未启用"
                    : requires && !r.getBoolean(10) ? "查看未启用" : null;
            ScopeKind kind = ScopeKind.values()[r.getInt(6)-1];
            if (reason == null) t.actions().add(op);
            t.permissions().add(new Permission(op,r.getString(4),r.getInt(5),kind,
                    kind == ScopeKind.NONE ? List.of() : SCOPES,r.getBoolean(7),reason==null,requires,
                    reason,actions.getOrDefault(code+"/"+op,List.of())));
            for (int i=1;i<=10;i++) signature.append('\0').append(r.getString(i));
            signature.append('\0').append(reason);
        });
        return new Snapshot(targets,digest(signature.toString()));
    }
}

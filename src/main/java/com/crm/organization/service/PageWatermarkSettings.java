package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PageWatermarkSettings {
    private final JdbcClient jdbc;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;

    PageWatermarkSettings(JdbcClient jdbc, OrganizationAccess access, OrganizationWrites writes) {
        this.jdbc = jdbc;
        this.access = access;
        this.writes = writes;
    }

    public record Config(@NotNull Boolean enabled,
                         @NotNull @Pattern(regexp = "SMALL|LARGE") String size,
                         @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String version) {}

    public Config get(String login) {
        access.requireAdministrator(access.employeeId(login));
        return read();
    }

    public Config update(String login, Config input) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireAdministrator(actor);
            int changed = jdbc.sql("""
                    UPDATE sys_config
                    SET config_value=JSON_OBJECT('enabled', CAST(? AS JSON), 'size', ?),
                        version=version+1, updated_by=?
                    WHERE config_key='security.page_watermark' AND config_type='SYSTEM'
                      AND CAST(version AS CHAR)=?
                    """).params(input.enabled().toString(), input.size(), actor, input.version()).update();
            Config current = read();
            if (changed == 0) throw ApiErrors.conflict("页面水印配置已变更，请重新读取");
            return current;
        });
    }

    private Config read() {
        return jdbc.sql("""
                SELECT config_value->>'$.enabled' = 'true' AS enabled,
                       config_value->>'$.size' AS size, CAST(version AS CHAR) AS version
                FROM sys_config
                WHERE config_key='security.page_watermark' AND config_type='SYSTEM'
                  AND JSON_TYPE(config_value->'$.enabled')='BOOLEAN'
                  AND config_value->>'$.size' IN ('SMALL','LARGE')
                """).query(Config.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "页面水印配置缺失或无效"));
    }
}

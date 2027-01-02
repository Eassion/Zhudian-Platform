package com.crm.organization.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crm.organization.entity.RoleEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface RoleMapper extends BaseMapper<RoleEntity> {
    // 旧角色仅在没有业务对象或项目成员引用时兼容为标准角色。详情与筛选共用同一表达式。
    String EFFECTIVE_TYPE = """
            CASE WHEN r.role_type IS NULL AND r.business_name IS NULL AND NOT EXISTS (
                SELECT 1 FROM crm_project_member p WHERE p.business_roles_bm_id = r.id
            ) THEN 1 ELSE r.role_type END
            """;

    @Select("""
            <script>
            SELECT * FROM (
                SELECT r.id, r.code, r.name, r.description, r.is_builtin AS builtin, r.enabled,
                       r.is_sys AS systemPreset, r.business_name AS businessCode, o.name AS businessLabel,
                       r.created_by, r.updated_by, r.created_at, r.updated_at, r.version,
                       """ + EFFECTIVE_TYPE + """
                         AS role_type
                FROM iam_role r LEFT JOIN sys_object o ON o.code = r.business_name
                <where>
                    NOT (r.is_builtin AND r.code='ORG_ADMIN')
                    <if test="id != null">AND r.id = #{id}</if>
                    <if test="keyword != null">
                        AND (LOCATE(#{keyword}, r.name) > 0 OR LOCATE(#{keyword}, r.code) > 0)
                    </if>
                </where>
            ) roles
            <if test="type != null">WHERE role_type = #{type}</if>
            ORDER BY builtin DESC, id ASC
            </script>
            """)
    List<RoleEntity> search(@Param("id") Long id, @Param("type") Integer type, @Param("keyword") String keyword);
}

package com.crm.organization.controller;

import com.crm.common.exception.ApiErrors;
import com.crm.common.web.Page;
import com.crm.organization.service.ObjectAccessService;
import com.crm.organization.service.ObjectAccessService.Access;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

import static com.crm.organization.service.ObjectAccessService.*;

@RestController
@RequestMapping("/api/org")
@Transactional(readOnly = true)
class BusinessRecordController {
    private final ObjectAccessService access;
    private final JdbcClient jdbc;

    BusinessRecordController(ObjectAccessService access, JdbcClient jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    record Item(long id, String name, Long ownerId, Long deptId, boolean readOnly, boolean canEdit) {}
    record Line(long id, long masterId, String name, String specifications, String unit) {}
    record Rename(@NotBlank @Size(max=512) String name) {}
    record Change(@Positive long id, @NotBlank @Size(max=512) String name) {}
    record Batch(@NotEmpty @Size(max=100) List<@NotNull @Valid Change> changes) {}

    @GetMapping("/{resource:expense-contracts|payment-requests}")
    Page<Item> list(Principal actor, @RequestParam(defaultValue="") @Size(max=128) String keyword,
                    @RequestParam(defaultValue="0") @Min(0) int page,
                    @RequestParam(defaultValue="20") @Min(1) @Max(100) int size,
                    @PathVariable String resource) {
        String object = resource.equals("expense-contracts") ? CONTRACT : PAYMENT;
        Access allowed = access.resolve(actor.getName(), object);
        String filter = from(allowed, object, "LIST") + " AND (:q='' OR LOCATE(:q,b.name)>0)";
        long count = jdbc.sql("SELECT COUNT(*)" + filter).params(allowed.params())
                .param("q", keyword.strip()).query(Long.class).single();
        var items = jdbc.sql(select(allowed) + filter + " ORDER BY b.id DESC LIMIT :size OFFSET :offset")
                .params(allowed.params()).param("q", keyword.strip()).param("size", size)
                .param("offset", (long) page * size).query(Item.class).list();
        return new Page<>(items, count, page, size);
    }

    private String select(Access allowed) {
        String edit = allowed.predicates().getOrDefault("EDIT", "FALSE");
        return "SELECT b.id,b.name,b.owner_id,b.dept_id,COALESCE(b.is_read_only,0) AS read_only,"
                + " COALESCE((" + edit + ") AND NOT COALESCE(b.is_read_only,0),0) AS can_edit";
    }

    private String from(Access allowed, String object, String action) {
        String table = switch (object) {
            case CONTRACT -> "crm_expense_contract";
            case PAYMENT -> "crm_payment_request";
            default -> throw ApiErrors.notFound("业务对象不存在");
        };
        return " FROM " + table + " b WHERE " + allowed.require(action);
    }

    @GetMapping("/expense-contracts/{id}")
    Item detail(Principal actor, @PathVariable @Positive long id) {
        return contract(access.resolve(actor.getName(), CONTRACT), id);
    }

    private Item contract(Access allowed, long id) {
        return jdbc.sql(select(allowed) + from(allowed, CONTRACT, "DETAIL") + " AND b.id=:id")
                .params(allowed.params()).param("id", id).query(Item.class).optional()
                .orElseThrow(() -> ApiErrors.notFound("合同不存在或不在可见范围内"));
    }

    @GetMapping("/expense-contracts/lease-lines/{id}")
    Line line(Principal actor, @PathVariable @Positive long id) {
        Access allowed = access.resolve(actor.getName(), CONTRACT);
        return jdbc.sql("""
                SELECT l.id,l.master_id,l.name,l.specifications,l.unit
                FROM crm_lease_contract_line l JOIN crm_expense_contract b ON b.id=l.master_id
                WHERE l.id=:id AND
                """ + allowed.require("DETAIL")).params(allowed.params()).param("id", id)
                .query(Line.class).optional().orElseThrow(() -> ApiErrors.notFound("明细不存在或不在可见范围内"));
    }

    @PutMapping("/expense-contracts/{id}")
    @Transactional
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void rename(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody Rename input) {
        Access allowed = access.resolve(actor.getName(), CONTRACT);
        update(allowed, List.of(new Change(id, input.name())));
    }

    @PutMapping("/expense-contracts/batch")
    @Transactional
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void batch(Principal actor, @Valid @RequestBody Batch input) {
        update(access.resolve(actor.getName(), CONTRACT), input.changes());
    }

    private void update(Access allowed, List<Change> changes) {
        String edit = allowed.require("EDIT");
        var names = new java.util.TreeMap<Long,String>();
        for (var change : changes) {
            String name = change.name().strip();
            var old = names.put(change.id(), name);
            if (old != null && !old.equals(name)) throw ApiErrors.badRequest("同一份合同不能提交不同名称");
        }
        // 固定加锁顺序，全部通过后再写入。同值更新也返回成功。
        var items = jdbc.sql(select(allowed) + from(allowed, CONTRACT, "EDIT") + " AND b.id IN (:ids) ORDER BY b.id FOR UPDATE")
                .params(allowed.params()).param("ids", names.keySet()).query(Item.class).list();
        if (items.size() != names.size()) throw ApiErrors.notFound("合同不存在或不在可见范围内");
        for (Item item : items) {
            if (item.readOnly()) throw ApiErrors.conflict("合同已锁定");
            if (!item.canEdit()) throw ApiErrors.forbidden("没有该合同的编辑权限");
        }
        names.forEach((id, name) -> jdbc.sql("""
                UPDATE crm_expense_contract b SET name=:name,updated_by=:actor
                WHERE b.id=:id AND NOT COALESCE(b.is_read_only,0) AND
                """ + edit).params(allowed.params()).param("name", name).param("id", id).update());
    }
}

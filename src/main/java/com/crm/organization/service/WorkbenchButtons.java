package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.repository.ObjectCatalogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
public class WorkbenchButtons {
    private final ObjectCatalogRepository objects;
    private final ObjectActionCatalog catalog;
    private final ObjectAccessService access;

    WorkbenchButtons(ObjectCatalogRepository objects, ObjectActionCatalog catalog, ObjectAccessService access) {
        this.objects=objects;
        this.catalog=catalog;
        this.access=access;
    }

    public record Result(List<String> visibleButtonApis, List<String> draftSaveScenes) {}

    @Transactional(readOnly=true)
    public Result get(String login, String code) {
        var object=objects.appearance(code,false);
        String source=object.parentCode()==null ? code : object.parentCode();
        var target=catalog.load(source).targets().get(source);
        if (target==null) throw ApiErrors.notFound("主对象不存在");
        var allowed=access.visibleActions(login,source,target.permissions());
        var apis=new ArrayList<String>();
        var scenes=new ArrayList<String>();
        for (var button:catalog.buttons(code)) {
            if (!source.equals(button.permissionObjectCode())) continue;
            boolean visible = switch (button.authorizationMode()) {
                case "OWNER" -> true;
                case "SCENARIO" -> {
                    if (allowed.contains("CREATE")) scenes.add("CREATE");
                    if (allowed.contains("EDIT")) scenes.add("EDIT");
                    yield !scenes.isEmpty();
                }
                default -> allowed.contains(button.actionCode());
            };
            if (visible) apis.add(button.buttonApi());
        }
        return new Result(apis,scenes);
    }
}

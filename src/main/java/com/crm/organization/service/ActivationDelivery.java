package com.crm.organization.service;

import com.crm.organization.dto.EmployeeRequests.Channel;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

// 受信的邮件/短信网关负责组装通知模板，业务系统不保存凭证明文。
@Component
class ActivationDelivery {
    private final Environment env;
    private final JsonMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    ActivationDelivery(Environment env, JsonMapper mapper) {
        this.env = env;
        this.mapper = mapper;
    }

    private URI endpoint(Channel channel) {
        String url = env.getProperty("CRM_ACTIVATION_" + channel + "_URL");
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url);
            if (uri.getHost() == null || uri.getUserInfo() != null) return null;
            if ("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                    && Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost()))) return uri;
        } catch (IllegalArgumentException ignored) {
            // 配置中可能包含敏感参数，不写入日志。
        }
        return null;
    }

    boolean available(Channel channel) {
        return endpoint(channel) != null;
    }

    boolean send(Channel channel, String destination, String token) {
        try {
            var message = Map.of("channel", channel, "destination", destination,
                    "activationToken", token, "expiresIn", ActivationService.LIFETIME);
            var request = HttpRequest.newBuilder(endpoint(channel)).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(message)));
            String key = env.getProperty("CRM_ACTIVATION_" + channel + "_KEY");
            if (key != null && !key.isBlank()) request.header("Authorization", "Bearer " + key);
            int status = client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            return status >= 200 && status < 300;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ignored) {
            // 用任务状态记录失败，禁止记录网关请求及响应正文。
        }
        return false;
    }
}

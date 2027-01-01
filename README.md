## 目录结构

```text
src/main/
├── java/com/crm/
│   ├── CrmApplication.java    Spring Boot 启动入口
│   ├── config/                应用安全配置
│   ├── common/                公共异常、密码校验和分页结构
│   └── organization/
│       ├── controller/        部门、员工、角色 HTTP 接口和参数校验
│       ├── service/           组织业务规则、权限校验、写入事务和进程内锁
│       ├── repository/        MyBatis-Plus 条件查询、分页和写入，JdbcClient 批量处理部门关联
│       ├── mapper/            BaseMapper 及连表查询支持
│       ├── entity/            MyBatis-Plus 实体与 MySQL 表映射
│       ├── dto/               接口请求模型
│       ├── model/             部门、员工、角色等数据模型
│       └── vo/                部门树、员工详情和角色详情响应
└── resources/
    ├── static/                标准权限组管理页
    ├── db/migration/          Flyway 版本化 SQL
    └── application.yml        应用配置
```

## 自动部署

推送到 main 后，GitHub Actions 自动构建、运行三组集成测试并发布后端。配置、健康检查与回退步骤见[部署说明](ops/README.md)。

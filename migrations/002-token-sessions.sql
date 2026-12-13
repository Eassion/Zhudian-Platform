-- 在已初始化的 CRM 数据库执行一次。
CREATE TABLE iam_session (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    account_id  BIGINT      NOT NULL,
    expires_at  DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_iam_session_expiration (expires_at),
    FOREIGN KEY (account_id) REFERENCES iam_account (id)
) ENGINE=InnoDB;

CREATE TABLE iam_session_token (
    refresh_hash      BINARY(32)  NOT NULL,
    access_hash       BINARY(32)  NOT NULL,
    session_id        BIGINT      NOT NULL,
    access_expires_at DATETIME(6) NOT NULL,
    refresh_used      BOOLEAN     NOT NULL DEFAULT FALSE,
    PRIMARY KEY (refresh_hash),
    UNIQUE KEY uq_iam_session_access_hash (access_hash),
    FOREIGN KEY (session_id) REFERENCES iam_session (id) ON DELETE CASCADE
) ENGINE=InnoDB;

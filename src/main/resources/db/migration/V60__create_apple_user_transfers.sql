CREATE TABLE apple_user_transfers (
    id                 BINARY(16)   NOT NULL,
    social_identity_id BINARY(16)   NOT NULL,
    source_provider_id VARCHAR(255) NOT NULL,
    target_team_id     VARCHAR(32)  NOT NULL,
    transfer_id        VARCHAR(255) NOT NULL,
    created_at         DATETIME     NOT NULL,
    updated_at         DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_apple_user_transfer_social_identity (social_identity_id),
    UNIQUE KEY uq_apple_user_transfer_id (transfer_id),
    INDEX idx_apple_user_transfer_target_team (target_team_id),
    CONSTRAINT fk_apple_user_transfer_social_identity
        FOREIGN KEY (social_identity_id) REFERENCES social_identities (id) ON DELETE CASCADE
);

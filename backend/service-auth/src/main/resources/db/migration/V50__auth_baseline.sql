-- Fresh PostgreSQL 17 schema. Domain objects stay separate from Flyway metadata.
SET LOCAL search_path TO public;

CREATE OR REPLACE FUNCTION public.auth_set_refresh_family_metadata()
 RETURNS trigger
 LANGUAGE plpgsql
 SET search_path TO '$user', 'public'
AS $function$
DECLARE
    stable_start TIMESTAMPTZ;
BEGIN
    INSERT INTO auth_session_families AS family (id, user_id, family_started_at)
    VALUES (NEW.family_id, NEW.user_id, COALESCE(NEW.family_started_at, NEW.created_at))
    ON CONFLICT (id) DO UPDATE SET id = EXCLUDED.id
        WHERE family.user_id = EXCLUDED.user_id
    RETURNING family.family_started_at INTO stable_start;

    IF NOT FOUND THEN
        RAISE foreign_key_violation USING MESSAGE = 'Refresh family must belong to the token owner';
    END IF;

    NEW.family_started_at := stable_start;
    IF NEW.session_token_version IS NULL AND EXISTS (
        SELECT 1 FROM users WHERE id = NEW.user_id AND token_version = 0
    ) THEN
        NEW.session_token_version := 0;
    END IF;
    RETURN NEW;
END;
$function$
;

CREATE TABLE public.account_deletion_audit (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    deleted_at timestamp with time zone NOT NULL,
    client_ip_masked character varying(45),
    workspaces_deleted integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_account_deletion_audit_workspaces CHECK ((workspaces_deleted >= 0))
);

CREATE TABLE public.auth_mfa_challenges (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    session_token_version integer NOT NULL,
    challenge_hash character varying(64) NOT NULL,
    purpose character varying(16) NOT NULL,
    attempt_count smallint DEFAULT 0 NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    consumed_at timestamp with time zone,
    CONSTRAINT auth_mfa_challenges_attempt_count_check CHECK (((attempt_count >= 0) AND (attempt_count <= 5))),
    CONSTRAINT auth_mfa_challenges_challenge_hash_check CHECK (((challenge_hash)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT auth_mfa_challenges_purpose_check CHECK (((purpose)::text = 'SIGN_IN'::text)),
    CONSTRAINT auth_mfa_challenges_session_token_version_check CHECK ((session_token_version >= 0))
);

CREATE TABLE public.auth_mfa_enrollments (
    user_id uuid NOT NULL,
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    family_id uuid NOT NULL,
    session_token_version integer NOT NULL,
    encrypted_seed bytea NOT NULL,
    key_id character varying(128) NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    CONSTRAINT auth_mfa_enrollments_encrypted_seed_check CHECK ((octet_length(encrypted_seed) > 0)),
    CONSTRAINT auth_mfa_enrollments_session_token_version_check CHECK ((session_token_version >= 0))
);

CREATE TABLE public.auth_mfa_factors (
    user_id uuid NOT NULL,
    encrypted_seed bytea NOT NULL,
    key_id character varying(128) NOT NULL,
    activated_at timestamp with time zone NOT NULL,
    last_accepted_step bigint NOT NULL,
    CONSTRAINT auth_mfa_factors_encrypted_seed_check CHECK ((octet_length(encrypted_seed) > 0)),
    CONSTRAINT auth_mfa_factors_last_accepted_step_check CHECK ((last_accepted_step >= 0))
);

CREATE TABLE public.auth_mfa_recovery_codes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    code_hash character varying(64) NOT NULL,
    issued_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone,
    CONSTRAINT auth_mfa_recovery_codes_check CHECK ((used_at >= issued_at)),
    CONSTRAINT auth_mfa_recovery_codes_code_hash_check CHECK (((code_hash)::text ~ '^[0-9a-f]{64}$'::text))
);

CREATE TABLE public.auth_mfa_verification_attempts (
    id bigint NOT NULL,
    user_id uuid NOT NULL,
    attempted_at timestamp with time zone NOT NULL
);

ALTER TABLE public.auth_mfa_verification_attempts ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.auth_mfa_verification_attempts_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);

CREATE TABLE public.auth_session_families (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    family_started_at timestamp with time zone NOT NULL
);

CREATE TABLE public.oauth_flows (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    state_hash character varying(64) NOT NULL,
    binding_hash character varying(64) NOT NULL,
    intent character varying(16) NOT NULL,
    user_id uuid,
    code_verifier character varying(128) NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    consumed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    family_id uuid,
    session_token_version integer,
    client_type character varying(16) DEFAULT 'WEB'::character varying NOT NULL,
    pkce_code_challenge character varying(128),
    mobile_redirect_uri character varying(255),
    client_state character varying(128),
    CONSTRAINT ck_oauth_flows_client_type CHECK (((client_type)::text = ANY ((ARRAY['WEB'::character varying, 'MOBILE'::character varying])::text[]))),
    CONSTRAINT ck_oauth_flows_intent CHECK (((intent)::text = ANY ((ARRAY['LOGIN'::character varying, 'LINK'::character varying, 'REAUTH'::character varying, 'MFA_ENROLLMENT'::character varying])::text[]))),
    CONSTRAINT ck_oauth_flows_mfa_binding CHECK (((((intent)::text = 'MFA_ENROLLMENT'::text) AND (family_id IS NOT NULL) AND (session_token_version IS NOT NULL)) OR (((intent)::text <> 'MFA_ENROLLMENT'::text) AND (family_id IS NULL) AND (session_token_version IS NULL)))),
    CONSTRAINT ck_oauth_flows_mobile_fields CHECK (((((client_type)::text = 'WEB'::text) AND (pkce_code_challenge IS NULL) AND (mobile_redirect_uri IS NULL) AND (client_state IS NULL)) OR (((client_type)::text = 'MOBILE'::text) AND ((intent)::text = 'LOGIN'::text) AND (pkce_code_challenge IS NOT NULL) AND (mobile_redirect_uri IS NOT NULL) AND (client_state IS NOT NULL)))),
    CONSTRAINT ck_oauth_flows_user CHECK ((((intent)::text = 'LOGIN'::text) = (user_id IS NULL))),
    CONSTRAINT oauth_flows_session_token_version_check CHECK ((session_token_version >= 0))
);

CREATE TABLE public.personal_access_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    name character varying(100) NOT NULL,
    token_prefix character varying(16) NOT NULL,
    token_hash character varying(64) NOT NULL,
    expires_at timestamp with time zone,
    last_used_at timestamp with time zone,
    revoked_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_personal_access_tokens_expiry CHECK (((expires_at IS NULL) OR (expires_at > created_at))),
    CONSTRAINT ck_personal_access_tokens_name CHECK (((char_length(btrim((name)::text)) >= 1) AND (char_length(btrim((name)::text)) <= 100))),
    CONSTRAINT ck_personal_access_tokens_prefix CHECK (((token_prefix)::text ~ '^dfp_[0-9a-f]{12}$'::text))
);

CREATE TABLE public.refresh_tokens (
    id uuid NOT NULL,
    family_id uuid NOT NULL,
    user_id uuid NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone,
    revoked_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    session_token_version integer,
    family_started_at timestamp with time zone NOT NULL,
    device_label character varying(80),
    CONSTRAINT ck_refresh_family_start CHECK ((family_started_at <= created_at)),
    CONSTRAINT refresh_tokens_session_token_version_check CHECK ((session_token_version >= 0))
);

CREATE TABLE public.user_identities (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    provider character varying(16) NOT NULL,
    provider_user_id character varying(64) NOT NULL,
    provider_login character varying(64),
    linked_at timestamp with time zone NOT NULL,
    last_sign_in_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_user_identities_provider CHECK (((provider)::text = 'GITHUB'::text))
);

CREATE TABLE public.user_identity_emails (
    identity_id uuid NOT NULL,
    email character varying(255) NOT NULL
);

CREATE TABLE public.users (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    email character varying(255) NOT NULL,
    password_hash character varying(255),
    full_name character varying(255) NOT NULL,
    avatar_url character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    status character varying(32) DEFAULT 'PENDING_VERIFICATION'::character varying NOT NULL,
    email_verified_at timestamp with time zone,
    token_version integer DEFAULT 0 NOT NULL,
    password_changed_at timestamp with time zone,
    CONSTRAINT ck_users_status CHECK (((status)::text = ANY ((ARRAY['PENDING_VERIFICATION'::character varying, 'ACTIVE'::character varying])::text[]))),
    CONSTRAINT ck_users_token_version CHECK ((token_version >= 0))
);

CREATE TABLE public.verification_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    token_hash character varying(64) NOT NULL,
    type character varying(32) NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    family_id uuid,
    session_token_version integer,
    CONSTRAINT ck_verification_tokens_mfa_binding CHECK (((((type)::text = 'OAUTH_MFA_ENROLLMENT'::text) AND (family_id IS NOT NULL) AND (session_token_version IS NOT NULL)) OR (((type)::text <> 'OAUTH_MFA_ENROLLMENT'::text) AND (family_id IS NULL) AND (session_token_version IS NULL)))),
    CONSTRAINT ck_verification_tokens_type CHECK (((type)::text = ANY ((ARRAY['EMAIL_VERIFICATION'::character varying, 'PASSWORD_RESET'::character varying, 'OAUTH_HANDOFF'::character varying, 'OAUTH_MOBILE_HANDOFF'::character varying, 'OAUTH_REAUTH'::character varying, 'OAUTH_MFA_ENROLLMENT'::character varying])::text[]))),
    CONSTRAINT verification_tokens_session_token_version_check CHECK ((session_token_version >= 0))
);

CREATE TABLE public.workspace_erasure_receipts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    erased_on_utc date NOT NULL,
    action character varying(64) NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_ws_erasure_receipts_action CHECK (((action)::text = 'WORKSPACE_DELETED'::text))
);

CREATE TABLE public.workspace_invitations (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    workspace_id uuid NOT NULL,
    email character varying(254) NOT NULL,
    role character varying(16) DEFAULT 'MEMBER'::character varying NOT NULL,
    token_hash character varying(64) NOT NULL,
    status character varying(16) DEFAULT 'PENDING'::character varying NOT NULL,
    invited_by uuid,
    expires_at timestamp with time zone NOT NULL,
    accepted_at timestamp with time zone,
    accepted_by uuid,
    revoked_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_workspace_invitations_accepted CHECK ((((status)::text = 'ACCEPTED'::text) = (accepted_at IS NOT NULL))),
    CONSTRAINT ck_workspace_invitations_email_lower CHECK (((email)::text = lower((email)::text))),
    CONSTRAINT ck_workspace_invitations_revoked CHECK ((((status)::text = 'REVOKED'::text) = (revoked_at IS NOT NULL))),
    CONSTRAINT ck_workspace_invitations_role CHECK (((role)::text = ANY ((ARRAY['ADMIN'::character varying, 'MEMBER'::character varying])::text[]))),
    CONSTRAINT ck_workspace_invitations_status CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'ACCEPTED'::character varying, 'REVOKED'::character varying])::text[])))
);

CREATE TABLE public.workspace_members (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    workspace_id uuid NOT NULL,
    user_id uuid NOT NULL,
    role character varying(50) DEFAULT 'MEMBER'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE public.workspace_security_audit_events (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    workspace_id uuid NOT NULL,
    action character varying(64) NOT NULL,
    resource_type character varying(32) NOT NULL,
    resource_id uuid,
    actor_kind character varying(32) NOT NULL,
    actor_id uuid,
    subject_id uuid,
    changed_fields text,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_ws_sec_audit_action CHECK (((action)::text = ANY ((ARRAY['WORKSPACE_SETTINGS_UPDATED'::character varying, 'WORKSPACE_MEMBER_ROLE_CHANGED'::character varying, 'WORKSPACE_MEMBER_REMOVED'::character varying, 'WORKSPACE_OWNERSHIP_TRANSFERRED'::character varying, 'WORKSPACE_INVITATION_CREATED'::character varying, 'WORKSPACE_INVITATION_REVOKED'::character varying, 'WORKSPACE_INVITATION_ACCEPTED'::character varying])::text[]))),
    CONSTRAINT ck_ws_sec_audit_actor_kind CHECK (((actor_kind)::text = ANY ((ARRAY['USER'::character varying, 'DELETED_USER'::character varying])::text[])))
);

CREATE TABLE public.workspaces (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(255) NOT NULL,
    slug character varying(100) NOT NULL,
    owner_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    default_board_id uuid
);

ALTER TABLE ONLY public.account_deletion_audit
    ADD CONSTRAINT account_deletion_audit_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.auth_mfa_challenges
    ADD CONSTRAINT auth_mfa_challenges_challenge_hash_key UNIQUE (challenge_hash);

ALTER TABLE ONLY public.auth_mfa_challenges
    ADD CONSTRAINT auth_mfa_challenges_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.auth_mfa_enrollments
    ADD CONSTRAINT auth_mfa_enrollments_id_key UNIQUE (id);

ALTER TABLE ONLY public.auth_mfa_enrollments
    ADD CONSTRAINT auth_mfa_enrollments_pkey PRIMARY KEY (user_id);

ALTER TABLE ONLY public.auth_mfa_factors
    ADD CONSTRAINT auth_mfa_factors_pkey PRIMARY KEY (user_id);

ALTER TABLE ONLY public.auth_mfa_recovery_codes
    ADD CONSTRAINT auth_mfa_recovery_codes_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.auth_mfa_recovery_codes
    ADD CONSTRAINT auth_mfa_recovery_codes_user_id_code_hash_key UNIQUE (user_id, code_hash);

ALTER TABLE ONLY public.auth_mfa_verification_attempts
    ADD CONSTRAINT auth_mfa_verification_attempts_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.auth_session_families
    ADD CONSTRAINT auth_session_families_id_user_id_key UNIQUE (id, user_id);

ALTER TABLE ONLY public.auth_session_families
    ADD CONSTRAINT auth_session_families_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.oauth_flows
    ADD CONSTRAINT oauth_flows_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.personal_access_tokens
    ADD CONSTRAINT personal_access_tokens_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.user_identity_emails
    ADD CONSTRAINT pk_user_identity_emails PRIMARY KEY (identity_id, email);

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.account_deletion_audit
    ADD CONSTRAINT uq_account_deletion_audit_user UNIQUE (user_id);

ALTER TABLE ONLY public.oauth_flows
    ADD CONSTRAINT uq_oauth_flows_state_hash UNIQUE (state_hash);

ALTER TABLE ONLY public.personal_access_tokens
    ADD CONSTRAINT uq_personal_access_tokens_hash UNIQUE (token_hash);

ALTER TABLE ONLY public.personal_access_tokens
    ADD CONSTRAINT uq_personal_access_tokens_prefix UNIQUE (token_prefix);

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT uq_user_identities_provider_user UNIQUE (provider, provider_user_id);

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT uq_user_identities_user_provider UNIQUE (user_id, provider);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT uq_users_email UNIQUE (email);

ALTER TABLE ONLY public.verification_tokens
    ADD CONSTRAINT uq_verification_tokens_hash UNIQUE (token_hash);

ALTER TABLE ONLY public.workspace_invitations
    ADD CONSTRAINT uq_workspace_invitations_token_hash UNIQUE (token_hash);

ALTER TABLE ONLY public.workspace_members
    ADD CONSTRAINT uq_workspace_member UNIQUE (workspace_id, user_id);

ALTER TABLE ONLY public.workspaces
    ADD CONSTRAINT uq_workspaces_slug UNIQUE (slug);

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT user_identities_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.verification_tokens
    ADD CONSTRAINT verification_tokens_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.workspace_erasure_receipts
    ADD CONSTRAINT workspace_erasure_receipts_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.workspace_invitations
    ADD CONSTRAINT workspace_invitations_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.workspace_members
    ADD CONSTRAINT workspace_members_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.workspace_security_audit_events
    ADD CONSTRAINT workspace_security_audit_events_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.workspaces
    ADD CONSTRAINT workspaces_pkey PRIMARY KEY (id);

CREATE INDEX idx_auth_mfa_attempts_time ON public.auth_mfa_verification_attempts USING btree (attempted_at);

CREATE INDEX idx_auth_mfa_attempts_user_time ON public.auth_mfa_verification_attempts USING btree (user_id, attempted_at);

CREATE INDEX idx_auth_mfa_challenges_expiry ON public.auth_mfa_challenges USING btree (expires_at);

CREATE INDEX idx_auth_mfa_challenges_user ON public.auth_mfa_challenges USING btree (user_id);

CREATE INDEX idx_auth_mfa_enrollments_expiry ON public.auth_mfa_enrollments USING btree (expires_at);

CREATE INDEX idx_auth_mfa_enrollments_family ON public.auth_mfa_enrollments USING btree (family_id);

CREATE INDEX idx_auth_session_families_user ON public.auth_session_families USING btree (user_id);

CREATE INDEX idx_oauth_flows_expires_at ON public.oauth_flows USING btree (expires_at);

CREATE INDEX idx_oauth_flows_mfa_family ON public.oauth_flows USING btree (family_id) WHERE (family_id IS NOT NULL);

CREATE INDEX idx_oauth_flows_user_id ON public.oauth_flows USING btree (user_id) WHERE (user_id IS NOT NULL);

CREATE INDEX idx_personal_access_tokens_user_live ON public.personal_access_tokens USING btree (user_id) WHERE (revoked_at IS NULL);

CREATE INDEX idx_refresh_tokens_expires_at ON public.refresh_tokens USING btree (expires_at);

CREATE INDEX idx_refresh_tokens_family_id ON public.refresh_tokens USING btree (family_id);

CREATE INDEX idx_refresh_tokens_owner_version_family ON public.refresh_tokens USING btree (user_id, session_token_version, family_started_at DESC, family_id DESC) WHERE (revoked_at IS NULL);

CREATE INDEX idx_refresh_tokens_user_id ON public.refresh_tokens USING btree (user_id);

CREATE INDEX idx_users_email ON public.users USING btree (email);

CREATE INDEX idx_users_status_created_at ON public.users USING btree (status, created_at);

CREATE INDEX idx_verification_tokens_expires_at ON public.verification_tokens USING btree (expires_at);

CREATE INDEX idx_verification_tokens_mfa_family ON public.verification_tokens USING btree (family_id) WHERE (family_id IS NOT NULL);

CREATE INDEX idx_verification_tokens_user_type ON public.verification_tokens USING btree (user_id, type);

CREATE INDEX idx_workspace_invitations_expires_at ON public.workspace_invitations USING btree (expires_at);

CREATE INDEX idx_workspace_members_user ON public.workspace_members USING btree (user_id);

CREATE INDEX idx_workspace_members_workspace ON public.workspace_members USING btree (workspace_id);

CREATE INDEX idx_workspaces_owner_id ON public.workspaces USING btree (owner_id);

CREATE INDEX idx_workspaces_slug ON public.workspaces USING btree (slug);

CREATE INDEX idx_ws_erasure_receipts_expires ON public.workspace_erasure_receipts USING btree (expires_at);

CREATE INDEX idx_ws_sec_audit_actor_id ON public.workspace_security_audit_events USING btree (actor_id) WHERE (actor_id IS NOT NULL);

CREATE INDEX idx_ws_sec_audit_subject_id ON public.workspace_security_audit_events USING btree (subject_id) WHERE (subject_id IS NOT NULL);

CREATE INDEX idx_ws_sec_audit_ws_created_id ON public.workspace_security_audit_events USING btree (workspace_id, created_at DESC, id DESC);

CREATE UNIQUE INDEX uq_verification_tokens_open_password_reset ON public.verification_tokens USING btree (user_id) WHERE (((type)::text = 'PASSWORD_RESET'::text) AND (used_at IS NULL));

CREATE UNIQUE INDEX uq_workspace_invitations_open ON public.workspace_invitations USING btree (workspace_id, email) WHERE ((status)::text = 'PENDING'::text);

CREATE TRIGGER trg_refresh_family_metadata BEFORE INSERT ON public.refresh_tokens FOR EACH ROW EXECUTE FUNCTION public.auth_set_refresh_family_metadata();

ALTER TABLE ONLY public.auth_mfa_challenges
    ADD CONSTRAINT auth_mfa_challenges_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.auth_mfa_enrollments
    ADD CONSTRAINT auth_mfa_enrollments_family_id_user_id_fkey FOREIGN KEY (family_id, user_id) REFERENCES public.auth_session_families(id, user_id);

ALTER TABLE ONLY public.auth_mfa_enrollments
    ADD CONSTRAINT auth_mfa_enrollments_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.auth_mfa_factors
    ADD CONSTRAINT auth_mfa_factors_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.auth_mfa_recovery_codes
    ADD CONSTRAINT auth_mfa_recovery_codes_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.auth_mfa_verification_attempts
    ADD CONSTRAINT auth_mfa_verification_attempts_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.auth_session_families
    ADD CONSTRAINT auth_session_families_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.oauth_flows
    ADD CONSTRAINT fk_oauth_flows_mfa_family FOREIGN KEY (family_id, user_id) REFERENCES public.auth_session_families(id, user_id);

ALTER TABLE ONLY public.oauth_flows
    ADD CONSTRAINT fk_oauth_flows_user FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.personal_access_tokens
    ADD CONSTRAINT fk_personal_access_tokens_user FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT fk_refresh_family_owner FOREIGN KEY (family_id, user_id) REFERENCES public.auth_session_families(id, user_id);

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT fk_user_identities_user FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.user_identity_emails
    ADD CONSTRAINT fk_user_identity_emails_identity FOREIGN KEY (identity_id) REFERENCES public.user_identities(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.verification_tokens
    ADD CONSTRAINT fk_verification_tokens_mfa_family FOREIGN KEY (family_id, user_id) REFERENCES public.auth_session_families(id, user_id);

ALTER TABLE ONLY public.verification_tokens
    ADD CONSTRAINT fk_verification_tokens_user FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.workspace_invitations
    ADD CONSTRAINT fk_workspace_invitations_accepted_by FOREIGN KEY (accepted_by) REFERENCES public.users(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.workspace_invitations
    ADD CONSTRAINT fk_workspace_invitations_invited_by FOREIGN KEY (invited_by) REFERENCES public.users(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.workspace_invitations
    ADD CONSTRAINT fk_workspace_invitations_workspace FOREIGN KEY (workspace_id) REFERENCES public.workspaces(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.workspace_members
    ADD CONSTRAINT fk_workspace_members_user FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.workspace_members
    ADD CONSTRAINT fk_workspace_members_workspace FOREIGN KEY (workspace_id) REFERENCES public.workspaces(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.workspaces
    ADD CONSTRAINT fk_workspaces_owner FOREIGN KEY (owner_id) REFERENCES public.users(id) ON DELETE RESTRICT;

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.workspace_security_audit_events
    ADD CONSTRAINT workspace_security_audit_events_workspace_id_fkey FOREIGN KEY (workspace_id) REFERENCES public.workspaces(id) ON DELETE CASCADE;

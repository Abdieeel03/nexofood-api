-- ==============================================================================
-- MIGRACIÓN: Mejoras en Trials (trial_days por plan y control trial_used por usuario)
-- Fecha: 2026-11
-- ==============================================================================

-- 1. SUBSCRIPTION_PLANS: días configurables de prueba gratuita (0 = sin trial)
ALTER TABLE subscription_plans
    ADD COLUMN IF NOT EXISTS trial_days INTEGER NOT NULL DEFAULT 0;

ALTER TABLE subscription_plans DROP CONSTRAINT IF EXISTS chk_subscription_plans_trial_days;
ALTER TABLE subscription_plans ADD CONSTRAINT chk_subscription_plans_trial_days
    CHECK (trial_days >= 0);

-- 2. SUBSCRIPTIONS: bandera para evitar trials infinitos por usuario
ALTER TABLE subscriptions
    ADD COLUMN IF NOT EXISTS trial_used BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE subscriptions
SET trial_used = TRUE
WHERE status IN ('TRIAL', 'EXPIRED', 'CANCELED', 'PAST_DUE');

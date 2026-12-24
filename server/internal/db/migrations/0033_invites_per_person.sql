-- An invite covers a person, not one browser: a device invite signs in up to
-- max_devices devices until redeem_until, each a device_tokens row and a
-- principal of its own. The row the invite was minted as holds its hash and its
-- count, and becomes the first device's; the others name it in invite_id.
--
-- The defaults are the single-use rule, which every invite made before this,
-- every lent tape and every server invite keeps: one device, until the invite
-- expires (redeem_until NULL). One already used stays used up.
ALTER TABLE device_tokens ADD COLUMN max_devices INTEGER NOT NULL DEFAULT 1;
ALTER TABLE device_tokens ADD COLUMN devices_used INTEGER NOT NULL DEFAULT 0 CHECK (devices_used <= max_devices);
ALTER TABLE device_tokens ADD COLUMN redeem_until INTEGER;
ALTER TABLE device_tokens ADD COLUMN invite_id INTEGER REFERENCES device_tokens(id) ON DELETE SET NULL;
UPDATE device_tokens SET devices_used = 1 WHERE redeemed_at IS NOT NULL;

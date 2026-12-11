-- Kids' profiles and audio (Pete, 2026-12-11): music and audiobooks carry no
-- rating a kid's ceiling could check, so a kid's profile reaches an audio
-- library only when an admin ticks it for that profile (Settings > Users).
-- Until now every new kid's profile was granted every library, audio
-- included. Those grants cannot be told apart from ones an admin ticked, so
-- every kid's audio grant is taken back here; tick again any that should stay.
DELETE FROM library_grants
WHERE user_id IN (SELECT id FROM users WHERE kid = 1)
  AND library_id IN (SELECT id FROM libraries WHERE kind IN ('music', 'audiobook'));

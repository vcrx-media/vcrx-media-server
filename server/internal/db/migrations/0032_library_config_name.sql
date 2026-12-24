-- The name vcrx.yaml declares a library by, so that renaming it in Settings
-- (libraries.name) does not make the next start add it a second time. NULL
-- until a start finds the library in vcrx.yaml, and for good for one that is
-- not there.
ALTER TABLE libraries ADD COLUMN config_name TEXT COLLATE NOCASE;

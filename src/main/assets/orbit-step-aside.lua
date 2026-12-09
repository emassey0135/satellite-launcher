-- Orbit step aside, a SandFly script for the Orbit Speak and Orbit Player.
--
-- Orbit's own apps (com.orbit.*), and apps that declare that they speak for themselves (the orbit.self_voicing
-- manifest flag), speak through Orbit's screen reader, so SandFly stays quiet in them instead of talking over them.
-- Notifications are still read while one of them is in front. Satellite's setup installs this. It is the Lua version
-- of the Backtalk script of the same name.

local manifest = {
  id = 'orbit-step-aside',
  name = 'Orbit step aside',
  author = 'Elijah Massey',
  version = '1.1',
  description = "Keeps SandFly quiet in Orbit's own apps and in apps that speak for themselves through Orbit's screen reader, so the two don't speak over each other. Notifications are still read.",
  minApiVersion = 1,
  testedApiVersion = 8,
  -- Runs in every app: 'screen' lets it see which app is in front, 'speech' lets it drop speech, and
  -- 'notifications' lets it still read notifications aloud while an app is otherwise silenced.
  permissions = { 'screen', 'speech', 'notifications' },
}

-- Whether the app in front speaks for itself. Speech hooks share 30 milliseconds, so this is worked out when the app
-- in front changes, not for each thing SandFly says.
local quiet = false

local function speaksForItself(app)
  if not app or type(app.package) ~= 'string' then return false end
  if app.package:sub(1, 10) == 'com.orbit.' then return true end
  return app.meta ~= nil and app.meta['orbit.self_voicing'] == true
end

-- Also called when the script loads, with the app in front then.
sf.onAppEnter(function(app) quiet = speaksForItself(app) end)

-- Notifications should still be heard while a self-voicing app is in front. The onSpeech hook below would otherwise
-- silence them, so say them here instead: a script's own speech doesn't go through onSpeech.
sf.onNotification(function(notification, text)
  if not quiet then return nil end -- other apps: SandFly says notifications as usual
  if text and text ~= '' then sf.speak(text) end
  return false
end)

-- Before SandFly says anything, say nothing while a self-voicing app is in front; otherwise leave it alone.
sf.onSpeech(function()
  if quiet then return false end
end)

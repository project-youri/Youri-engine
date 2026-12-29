# Wallpaper Engine compatibility (scene projects)

Each scene writes `compat_report.txt` into its project folder after loading (and whenever a shader fails on the
device). The Extension section shows the first lines of it as "⚠ Not fully supported".

## Supported
- Picture layers: transform, tint, brightness, alpha, additive blend, puppet (bone) animation
- Effects with the project's own shaders (GLSL → GLSL ES translation): masks, multi-pass effects, render targets
  with `scale` (blur works on a quarter-size buffer), `previous`/named bindings, array uniforms
- Headers: common.h, common_perspective.h, common_blur.h (blur3/5/7/9/13 + "a" variants), common_blending.h
  (Normal exact, other blend modes approximated), common_composite.h
- Audio-reactive effects (g_AudioSpectrum16/32/64) and compose/fullscreen layers that only run effects
- SceneScript: a JavaScript interpreter (WeJs: functions, arrow functions, closures, template strings, switch/try,
  Date, Math, arrays, Vec2/3/4, WEMath, WEColor, engine, thisLayer, shared). Runs text layers (clock, date …) and
  scripts on origin / scale / angles / alpha / visible / colour / effect values; re-evaluated every frame
- Camera parallax: phone tilt (accelerometer) shifts layers by their parallaxDepth (strength is an approximation)
- Blend modes: all standard Photoshop modes (WE's own numbering is not public: Photoshop order assumed)
- Alignment (Fit / Cover / Stretch / Free), colour tuning, mute / speed / pitch apply to scenes like to videos
- Web wallpapers: page runs in a WebView on a virtual display (WebGL works), touches are forwarded
- Particles: sphere/box emitters, lifetime/size/alpha/velocity/colour/rotation initializers, movement, alphafade,
  size/alpha/colour change, angular movement, sprite + sprite-trail renderers, instance overrides, child systems
- Ambient `sound` objects (looped while visible)
- User properties (Extension section) bound to visibility, alpha, colour, effect values and script properties

## Not (yet) supported – reported in compat_report.txt
- Animated sprite-sheet particles (e.g. birds), control points, turbulence/vortex/attract operators
- Bloom, camera shake, lights, 3D models
- SceneScript: regular expressions, classes, async, cursor events, timers
- Blend mode numbering is assumed (see above)
- WE's built-in particle pictures are not inside wallpapers: a generic stand-in is painted

## Checked offline (no device needed)
- All shader passes of the two sample wallpapers translate and validate as GLSL ES 1.00 (glslangValidator)
- WeJs output equals Node.js on 480 clock/date cases and 67/68 JS expressions
- The `we` package compiles against the real android.jar

package app.finlet.store3d

/** GLSL ES 3.00. Fragment work is kept to one or two texture reads and a multiply. */
internal object Shaders {
    const val STATIC_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;
layout(location = 2) in vec4 aColor;
layout(location = 3) in float aLayer;
uniform mat4 uVp;
uniform float uDim;
out highp vec3 vUv;
out mediump vec3 vColor;
void main() {
  gl_Position = uVp * vec4(aPos, 1.0);
  vUv = vec3(aUv / 256.0, aLayer);
  vColor = aColor.rgb * (1.9921875 * uDim);
}"""
    const val STATIC_FRAGMENT = """#version 300 es
precision mediump float;
uniform mediump sampler2DArray uMaterial;
in highp vec3 vUv;
in mediump vec3 vColor;
out vec4 o;
void main() { o = vec4(texture(uMaterial, vUv).rgb * vColor, 1.0); }"""

    const val FLOOR_VERTEX = """#version 300 es
layout(location = 0) in vec4 aPos;
uniform mat4 uVp;
uniform vec4 uRoom;
out highp vec2 vUv;
out mediump vec2 vLight;
void main() {
  vec3 p = vec3(aPos.x, 0.0, aPos.y);
  gl_Position = uVp * vec4(p, 1.0);
  vUv = p.xz / 2.4;
  vLight = (p.xz - uRoom.xy) / uRoom.zw;
}"""
    const val FLOOR_FRAGMENT = """#version 300 es
precision mediump float;
uniform mediump sampler2DArray uMaterial;
uniform mediump sampler2D uLight;
uniform float uDim;
in highp vec2 vUv;
in mediump vec2 vLight;
out vec4 o;
void main() {
  o = vec4(texture(uMaterial, vec3(vUv, 1.0)).rgb * texture(uLight, vLight).rgb * uDim, 1.0);
}"""

    /** Instanced cases. z of iRot packs the array layer and the lean. */
    const val CASE_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aLook;
layout(location = 2) in vec4 iPos;
layout(location = 3) in vec4 iRot;
layout(location = 4) in vec4 iLight;
uniform mat4 uVp;
uniform vec3 uEye;
uniform float uDim;
out mediump vec3 vUv;
out mediump vec4 vLight;
out mediump float vSheen;
void main() {
  float layer = floor(iRot.z);
  float lean = (iRot.z - layer) * 1.6666667;
  vec3 p = aPos * vec3(iPos.w, iRot.w, iLight.w);
  float cl = cos(lean), sl = sin(lean);
  p = vec3(p.x, p.y * cl + p.z * sl, p.z * cl - p.y * sl);
  vec3 w = iPos.xyz + vec3(p.x * iRot.x + p.z * iRot.y, p.y, p.z * iRot.x - p.x * iRot.y);
  gl_Position = uVp * vec4(w, 1.0);
  vUv = vec3(aLook.xy, layer);
  vLight = vec4(iLight.rgb * (aLook.z * uDim), aLook.w);
  vec3 eye = normalize(uEye - w);
  vSheen = aPos.x * 1.3 + aPos.y * 0.6 + dot(eye, vec3(iRot.x, 0.0, -iRot.y)) * 2.2 + eye.y * 0.9 + 0.25;
}"""

    const val CASE_ART_FRAGMENT = """#version 300 es
precision mediump float;
uniform mediump sampler2DArray uArt;
uniform vec3 uPlastic;
in mediump vec3 vUv;
in mediump vec4 vLight;
in mediump float vSheen;
out vec4 o;
void main() {
  vec3 c = mix(texture(uArt, vUv).rgb, uPlastic, vLight.a) * vLight.rgb;
  float s = max(0.0, 1.0 - abs(vSheen) * 2.2);
  o = vec4(c + vLight.rgb * (s * s * 0.10), 1.0);
}"""

    /** [CASE_ART_FRAGMENT] for a case off its shelf: 576x768 across half the screen is finer than mediump can point at. */
    const val ACTOR_ART_FRAGMENT = """#version 300 es
precision mediump float;
uniform mediump sampler2DArray uArt;
uniform vec3 uPlastic;
in highp vec3 vUv;
in mediump vec4 vLight;
in mediump float vSheen;
out vec4 o;
void main() {
  vec3 c = mix(texture(uArt, vUv).rgb, uPlastic, vLight.a) * vLight.rgb;
  float s = max(0.0, 1.0 - abs(vSheen) * 2.2);
  o = vec4(c + vLight.rgb * (s * s * 0.10), 1.0);
}"""
    const val CASE_FAR_FRAGMENT = """#version 300 es
precision mediump float;
uniform mediump sampler2DArray uArt;
uniform vec3 uPlastic;
in mediump vec3 vUv;
in mediump vec4 vLight;
out vec4 o;
void main() { o = vec4(mix(texture(uArt, vUv).rgb, uPlastic, vLight.a) * vLight.rgb, 1.0); }"""
    const val CASE_FLAT_FRAGMENT = """#version 300 es
precision mediump float;
uniform vec3 uPlastic;
in mediump vec3 vUv;
in mediump vec4 vLight;
out vec4 o;
void main() { o = vec4(mix(vec3(0.45), uPlastic, vLight.a) * vLight.rgb, 1.0); }"""

    /** One case with its own matrix. */
    const val ACTOR_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aLook;
uniform mat4 uVp;
uniform mat4 uModel;
uniform vec3 uEye;
uniform vec3 uTint;
uniform float uLayer;
out highp vec3 vUv;
out mediump vec4 vLight;
out mediump float vSheen;
void main() {
  vec4 w = uModel * vec4(aPos, 1.0);
  gl_Position = uVp * w;
  vUv = vec3(aLook.xy, uLayer);
  vLight = vec4(uTint * aLook.z, aLook.w);
  vec3 eye = normalize(uEye - w.xyz);
  vSheen = aPos.x * 1.1 + aPos.y * 0.5 + dot(eye, normalize(uModel[0].xyz)) * 1.6 + 0.62;
}"""

    /** Unlit pictures: sign faces and the street. */
    const val PICTURE_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aUv;
uniform mat4 uVp;
out mediump vec3 vUv;
void main() { gl_Position = uVp * vec4(aPos, 1.0); vUv = aUv; }"""
    const val SIGN_FRAGMENT = """#version 300 es
precision mediump float;
uniform mediump sampler2DArray uArt;
uniform float uDim;
in mediump vec3 vUv;
out vec4 o;
void main() { o = vec4(texture(uArt, vUv).rgb * uDim, 1.0); }"""
    const val STREET_FRAGMENT = """#version 300 es
precision mediump float;
uniform mediump sampler2D uArt;
uniform float uDim;
in mediump vec3 vUv;
out vec4 o;
void main() { o = vec4(texture(uArt, vUv.xy).rgb * uDim, 1.0); }"""

    /** Additive light: halos, the highlight's glow, the sheen on glass. */
    const val GLOW_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;
layout(location = 2) in vec3 aColor;
uniform mat4 uVp;
uniform float uDim;
out mediump vec2 vUv;
out mediump vec3 vColor;
void main() { gl_Position = uVp * vec4(aPos, 1.0); vUv = aUv; vColor = aColor * uDim; }"""
    const val GLOW_FRAGMENT = """#version 300 es
precision mediump float;
in mediump vec2 vUv;
in mediump vec3 vColor;
out vec4 o;
void main() {
  vec2 e = max(vec2(0.0), 1.0 - vUv * vUv);
  float k = e.x * e.y;
  o = vec4(vColor * (k * k), 1.0);
}"""
    const val GLASS_FRAGMENT = """#version 300 es
precision mediump float;
in mediump vec2 vUv;
in mediump vec3 vColor;
out vec4 o;
void main() {
  float f = fract(vUv.x * 1.3);
  float k = smoothstep(0.42, 0.50, f) * (1.0 - smoothstep(0.62, 0.66, f)) + 0.5 * smoothstep(0.70, 0.72, f) * (1.0 - smoothstep(0.76, 0.80, f));
  o = vec4(vColor * (0.25 + k), 1.0);
}"""
}

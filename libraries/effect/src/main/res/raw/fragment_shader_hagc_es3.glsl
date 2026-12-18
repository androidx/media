#version 300 es
// Copyright 2026 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

// ES 3 fragment shader that applies HAGC (ST 2094-50) reference-white scaling
// and up to two 1D gain-LUT curves to linear BT.2020 display-referred light.

precision highp float;
precision highp int;
precision highp sampler2D;

// Must match HagcGlTextureFrameProcessor.GlGainLut.LUT_SIZE.
const float LUT_SIZE = 256.0;

uniform sampler2D uTexSampler;
// 256x1 GL_RG16F 1D gain LUT: .r holds curve 0 linear gain, .g holds curve 1.
uniform sampler2D uGainLut;
uniform float uReferenceWhiteRatio;
uniform float uMaxLinearInput;
uniform int uCurveCount;
// ST 2094-50 Clause 6.4 normalized ComponentMix scalar weights (not a
// color-space matrix): (red, green, blue) and (max, min, component) for up to
// two curves.
uniform vec3 uComponentMixRgbWeights0;
uniform vec3 uComponentMixMaxMinComponentWeights0;
uniform vec3 uComponentMixRgbWeights1;
uniform vec3 uComponentMixMaxMinComponentWeights1;

in vec2 vTexSamplingCoord;
out vec4 outColor;

// Samples the 1D gain LUT for a GL display-linear input (1.0 = 203 nits).
// The LUT holds pre-baked linear gains 2^(weight * GainCurve(x)) from
// ST 2094-50 Clause 6.5.3 Formulas (11)-(12) and Clause 6.2.5 Formulas (2)-(3).
float sampleGainLut(float linearInput, int curveIndex) {
  // TODO: b/575451990 - Lift the 1,000-nit uMaxLinearInput cap for
  // PQ/high-headroom content, extrapolate inputs above uMaxLinearInput per
  // Clause 6.5.3 Formula (12) by scaling the last LUT entry by
  // pow(uMaxLinearInput / linearInput, curveWeight) with per-curve weight
  // uniforms (uCurveWeight0/uCurveWeight1; unweighted uMaxLinearInput /
  // linearInput over-compresses when curveWeight < 1 or two curves are
  // active), and support generic gain application color spaces.
  float normalizedInput = clamp(linearInput / uMaxLinearInput, 0.0, 1.0);
  // Map [0, 1] to first..last texel centers so endpoints sample slots 0 and
  // LUT_SIZE - 1 directly; y = 0.5 samples the center of the single-row 256x1
  // texture.
  float lutTexCoordX =
      normalizedInput * ((LUT_SIZE - 1.0) / LUT_SIZE) + (0.5 / LUT_SIZE);
  vec2 sampledGains = texture(uGainLut, vec2(lutTexCoordX, 0.5)).rg;
  return curveIndex == 0 ? sampledGains.r : sampledGains.g;
}

// Evaluates the weighted linear color gain for one active alternate image
// (ST 2094-50 Clause 6.3.2 and Clause 6.4.3 Formulas (9)-(10)).
vec3 evaluateColorGain(
    vec3 color,
    vec3 componentMixRgbWeights,
    vec3 componentMixMaxMinComponentWeights,
    int curveIndex) {
  // Clause 6.4.3, Formula (9): common component mix shared by R, G, and B.
  float commonMix =
      dot(componentMixRgbWeights, color)
          + componentMixMaxMinComponentWeights.x
              * max(max(color.r, color.g), color.b)
          + componentMixMaxMinComponentWeights.y
              * min(min(color.r, color.g), color.b);
  // Clause 6.4.3, Formula (10) & Clause 6.3.2: when the per-component weight is
  // zero, all three channels share commonMix so one LUT lookup suffices.
  if (componentMixMaxMinComponentWeights.z == 0.0) {
    return vec3(sampleGainLut(commonMix, curveIndex));
  }
  // Clause 6.4.3, Formula (10): per-component mixed input
  // M_c = k_c * c + commonMix.
  vec3 mixedInput =
      componentMixMaxMinComponentWeights.z * color + vec3(commonMix);
  // Clause 6.3.2: evaluate the color gain function for each mixed component.
  return vec3(
      sampleGainLut(mixedInput.r, curveIndex),
      sampleGainLut(mixedInput.g, curveIndex),
      sampleGainLut(mixedInput.b, curveIndex));
}

void main() {
  vec4 inputColor = texture(uTexSampler, vTexSamplingCoord);
  vec3 totalGain = vec3(uReferenceWhiteRatio);
  // Clause 6.2.5, Formula (4): combine 0, 1, or 2 active curves' weighted log2
  // gains multiplicatively in linear space (2^(a + b) = 2^a * 2^b).
  if (uCurveCount > 0) {
    totalGain *= evaluateColorGain(
        inputColor.rgb,
        uComponentMixRgbWeights0,
        uComponentMixMaxMinComponentWeights0,
        0);
  }
  if (uCurveCount > 1) {
    totalGain *= evaluateColorGain(
        inputColor.rgb,
        uComponentMixRgbWeights1,
        uComponentMixMaxMinComponentWeights1,
        1);
  }
  // Clause 6.2.5, Formula (5): apply total gain (including reference-white
  // scaling) to linear BT.2020 RGB.
  outColor = vec4(inputColor.rgb * totalGain, inputColor.a);
}

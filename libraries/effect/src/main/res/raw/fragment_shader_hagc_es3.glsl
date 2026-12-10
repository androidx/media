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

// ES 3 fragment shader that normalizes linear BT.2020 display-referred light by
// the HAGC (ST 2094-50) HDR reference white ratio.

precision highp float;
precision highp sampler2D;

uniform sampler2D uTexSampler;
uniform float uReferenceWhiteRatio;

in vec2 vTexSamplingCoord;
out vec4 outColor;

void main() {
  vec4 inputColor = texture(uTexSampler, vTexSamplingCoord);
  outColor = vec4(inputColor.rgb * uReferenceWhiteRatio, inputColor.a);
}

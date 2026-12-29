# Raw Resource Test Data

`dynamic_feature_resources.arsc` is a minimal compiled Android resource table
with dynamic feature package ID `0x80`, containing a single raw resource entry
`0x80010000` (`raw/test` -> `res/raw/test`).

To regenerate it with `aapt2` from Android SDK Build-Tools:

```shell
mkdir -p /tmp/arsc/res/raw /tmp/arsc/compiled /tmp/arsc/out
printf '<manifest package="androidx.media3.datasource.test.feature" />\n' \
  > /tmp/arsc/AndroidManifest.xml
printf 'dynamic feature resource\n' > /tmp/arsc/res/raw/test
aapt2 compile /tmp/arsc/res/raw/test -o /tmp/arsc/compiled
aapt2 link \
  --package-id 0x80 \
  --manifest /tmp/arsc/AndroidManifest.xml \
  --output-to-dir \
  -o /tmp/arsc/out \
  /tmp/arsc/compiled/raw_test.flat
cp /tmp/arsc/out/resources.arsc \
  libraries/test_data/src/test/assets/media/rawresources/dynamic_feature_resources.arsc
```

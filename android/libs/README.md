# android/libs

`core-3.5.3.jar` — [ZXing core](https://github.com/zxing/zxing) 3.5.3, нужен
QR-сканеру (`QrScanActivity`). Взят из Maven Central:

```
https://repo1.maven.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar
```

Лицензия — Apache License 2.0. `build.sh` кладёт jar в classpath `javac`
и в `d8`, поэтому Gradle не нужен.

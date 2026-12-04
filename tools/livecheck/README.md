# LiveCheck

Печатает значения формул и конфигов Interlude из собранного GameServer.jar (через reflection) и из папок config/data.
Если метода нет в старой сборке, печатается значение старой формулы из кода main.

```bash
JAVA=/path/to/jdk-27/bin
$JAVA/javac -cp GameServer.jar LiveCheck.java
cd runtime/game   # нужен data/stats/statBonus.xml
$JAVA/java -cp /path/GameServer.jar:../libs/*:/path/to/livecheck LiveCheck "ПОСЛЕ" config data
```

Результат для main (3230d3f7) и ветки interlude-formulas лежит в `before-after.txt`.

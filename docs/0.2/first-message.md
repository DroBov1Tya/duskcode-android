Используй `rememberSaveable`. Compose восстановит значение после пересоздания Activity.

```kotlin
var text by rememberSaveable {
    mutableStateOf("")
}

TextField(
    value = text,
    onValueChange = { text = it }
)
```

Обычный `remember` переживает рекомпозицию, но при повороте экрана текст может сброситься.

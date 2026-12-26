# Contributing

- **Bugs:** open an issue with the app version, Android version, phone model and the steps to repeat it.
- **Changes:** for anything larger than a small fix, open an issue first so the approach can be agreed.
- **Never post** server links, configurations, private keys, IP addresses or full logs. Issues are public.

Before a pull request, run this from `V2rayNG/`:

```bash
./gradlew :app:testPlaystoreDebugUnitTest :app:compilePlaystoreDebugKotlin
```

Keep each pull request to one subject. Put text the user sees in the Android resources, in English and
Persian. Contributions are published under the [GPL-3.0](LICENSE), like the rest of the project.

# AndroidIDE Changelog

{{#releases}}
## [{{name}}](https://github.com/Wadamzmail/AndroidIDE/releases/tag/{{name}}) ({{date}})

{{#sections}}
### {{name}}

{{#commits}}
* [{{#short5}}{{sha}}{{/short5}}](https://github.com/Wadamzmail/AndroidIDE/commit/{{sha}}) {{message.shortMessage}} ({{authorAction.identity.name}})

{{/commits}}
{{^commits}}
No changes.
{{/commits}}
{{/sections}}
{{^sections}}
No changes.
{{/sections}}
{{/releases}}
{{^releases}}
No releases.
{{/releases}}

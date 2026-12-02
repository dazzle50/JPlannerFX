# Coding and comment conventions

Preserve the project's established style when updating or replacing code. Refactoring must not silently replace its comment conventions with a different style. Apply style changes to the code being worked on; avoid unrelated whole-project formatting.

When replacing or renaming a Java type, also consult its previous version in version control, when available. Preserve useful documentation, updating it to describe the new implementation accurately.

For other languages, follow the project's established language-specific conventions.

## Working practices

- Preserve unrelated changes already in the working tree; do not overwrite or revert them.
- Keep changes focused on the task. Avoid unrelated refactoring, new dependencies, and public API changes unless needed for the task.
- On completion, briefly state what changed, what was checked, and any remaining limitations.

## Design and implementation

- Prefer straightforward control flow, even if it takes a few more lines.
- Add or keep a blank line between distinct steps. Keep related statements together.
- Follow established patterns in the project. Prefer familiar Java constructs; avoid exotic language techniques or clever abstractions when a straightforward solution is sufficient.
- Before introducing a new implementation pattern, inspect nearby code and comparable features. Follow the relevant existing approach for class structure, UI behaviour, validation, and undo/redo. If existing approaches differ, prefer the closest comparable implementation unless it has a clear defect.
- Avoid unnecessary helper methods and layers of indirection. Extract a helper when it meaningfully clarifies the code, reduces duplication, or supports reuse.
- Make code easy to use and reuse through clear names, straightforward interfaces, and minimal coupling. Avoid speculative generalisation for needs the project does not have.
- In performance-sensitive code, choose efficient algorithms and data structures, avoid unnecessary repeated work and allocations, and measure uncertain trade-offs. Check what range, precision, and rounding the calculation actually requires, and prefer primitive arithmetic when it meets those needs. Keep optimisations focused and explain any non-obvious complexity they add.

## Existing conventions

- Format only the code you change and match the surrounding style. Use the project’s Eclipse formatter profile when it can do both.
- Retain the file's naming conventions, including existing `m_` field names. Renamed or replacement Java types inherit their predecessor’s field naming conventions; meaningful field renames must retain the existing prefix. Do not rename variables solely to impose another convention.
- Preserve existing licence headers. Follow `.gitattributes` where it specifies line endings. Otherwise, preserve existing files’ working-tree line endings and match nearby files of the same type when creating a file. In a file with mixed line endings, match the surrounding lines when editing and leave untouched lines as they are.

## Comments and documentation

- Preserve existing banners. Add a three-line asterisk banner if one is missing when you add, rename, or replace a top-level Java class, record, interface, or enum. Briefly describe the type’s purpose/intent. For new nested types, use a single-line comment.
- Preserve existing asterisk separators. Add a separator before each new constructor or method in a named Java type, including nested types, interface methods, and compact record constructors. Separators are optional in anonymous classes. Label each separator with `constructor` or the method name. Place the separator before any associated comments, Javadoc, and annotations. When renaming a method, update its separator label to match; constructor labels remain `constructor`. Match the width and alignment of nearby separators. If there are none, follow the embedded examples.
- Use short trailing field comments describing each field's purpose.
- When you add a Java method or constructor or change its signature or body, start its body, if present, with a one-line `//` comment summarising its purpose/intent.
- Use short comments to mark the main steps in a method and help readers see how they fit together. Explain what a step accomplishes or why it is needed when its purpose is unclear. Keep useful comments with the code they describe. Start comments with a lowercase word by default.
- Explain non-obvious validation rules, object identity, undo behaviour, and ordering constraints.
- Do not introduce new Javadoc unless explicitly asked to add it. Preserve and update useful existing Javadoc when moving or replacing code. Correct errors in existing Javadoc for code you change, move, or replace.
- Keep source comments focused on the code; omit conversational history and temporary implementation notes.

## Embedded examples

### Class banner, field comments, and method separators

Place each banner before its top-level type declaration.

```java
import java.util.List;

/*************************************************************************************************/
/******************************** Collection of names for lookup *********************************/
/*************************************************************************************************/

public class NameCollection
{
  private final List<String> m_names; // names available for lookup

  /***************************************** constructor *****************************************/
  public NameCollection( List<String> names )
  {
    // copy names so later changes to the supplied list do not affect lookup
    m_names = List.copyOf( names );
  }

  /******************************************* contains ******************************************/
  public boolean contains( String name )
  {
    // check for an exact match among the stored names
    return m_names.contains( name );
  }
}
```

### Validation, undo, and ordering comments

Explain the reason for a constraint or sequence beside the relevant code. The example below assumes an undo interface and an existing `apply` method.

```java
  /******************************************** undo *********************************************/
  @Override
  public void undo()
  {
    // revert command using the saved values to restore the original state
    apply( oldValues );
  }
```

Other useful block-comment patterns include:

```java
// validate all entries before changing the collection to avoid partial updates
// restore the same objects so existing references remain valid
// restore items from lowest to highest original index so each item returns to its original position
// reserve supplied names first so generated defaults cannot take a later entry's name
// refresh the view after the current edit has finished committing
```

# Markup editor and inline comment form

How the markup editors of the site (`.markup-tabs` in the topic, comment, profile and group forms) and the inline
comment form of the topic page are built. `AGENTS.md` keeps only a summary of this; the details live here.

## Files

| File | Role |
|------|------|
| `src/main/webapp/js/markup-editor.js` | The logic of the editor, global `MarkupEditor`: commands for Markdown and LORCODE |
| `src/main/webapp/js/add-form.js` | The UI on top of it: toolbar, preview tabs, the inline comment form |
| `src/main/webapp/sass/_form.scss` | Styles of the toolbar, the tabs and the inline comment form |
| `src/main/webapp/sass/_base.scss` | `resize: vertical` on the reply field |
| `src/test/js/*.test.js` | JS tests, see [Tests](#tests) |
| `src/test/js/fake-textarea.js`, `src/test/js/fake-element.js` | Helpers of the JS tests: a textarea and an element without the DOM |

## Markup editor

### Logic and UI

Markup editors (`.markup-tabs` in the topic, comment, profile and group forms) are split in two:

- `markup-editor.js` (global `MarkupEditor`) is the logic: commands for Markdown and LORCODE, finding markup that is
  already there, editing the textarea. It must not touch the DOM at load time — that is what keeps it loadable in Node
  for the JS tests.
- `add-form.js` builds the UI on top of it (preview tabs `initPreviewTabs`, toolbar `initMarkupToolbar`); styles live
  in `sass/_form.scss`.

### Loading

Pages load both files with a single call — `$script(['/js/markup-editor.js?<lor:assetVersion/>',
'/js/add-form.js?<lor:assetVersion/>'], 'markup-editor')` — which fetches them in parallel; they execute in either
order. `$script.ready('markup-editor')` fires once both have executed, and only code running inside it may touch
`MarkupEditor`: `initPreviewTabs` waits for it itself, so it is safe to call from anywhere (including a DOM-ready
callback, which does *not* wait for the second file). A page that needs code after loading uses
`$script.ready('markup-editor', function () {...})`. `markup-editor-loading.test.js` checks that every page registers
the name — without it `initPreviewTabs` would never run.

### Enter in lists and code blocks

Enter in a list item continues the list, and a second Enter on the empty item leaves it — a LORCODE list gets its
closing `[/list]`. Inside code blocks Enter is left to the browser. The logic is `editor.newline()` in
`markup-editor.js`, the key handlers live in `initMarkupToolbar`. Shift+Enter stays a plain line break, and a
`beforeinput` handler covers mobile keyboards that do not report Enter in `keydown`.

## Inline comment form

On the topic page every message has a `div.reply` with two kinds of links: `comment-message.jsp?…`, an answer to the
topic, and `add_comment.jsp?…`, an answer to a comment. Without JavaScript they open the standalone pages. When the page
renders the form's container hidden (inline replies mode), `add-form.js` binds both links (`bindReplyLink`), and a click
moves the single `#commentForm` container under the message (`#comment-<id>`, or `#topic-<id>` for the topic), sets
`replyto` and opens the form in place; a click on the same target closes it. Otherwise the form stays where the page
rendered it, at the end of the topic.

### Reply field size

The reply field of the inline comment form (`#commentForm` inside `.comment-form-inline` on the topic page) is sized by
CSS alone (`sass/_form.scss`): 5 lines by default (`min-height`), it grows with the text (`field-sizing: content`) up
to the window (`max-height`) and then scrolls; in browsers without `field-sizing` it stays 5 lines. The resize handle
is kept but height-only (`resize: vertical` on `#commentForm`/`#messageForm` textareas in `sass/_base.scss` — width
must not be user-changeable): a drag sets an inline height, and the field stops following the text until the page is
reloaded. 5 lines is a plain `em` value over an explicit `line-height`.

### Autoscroll

The autoscroll of the inline comment form (`revealInlineForm` in `add-form.js`) measures the *visible* viewport
(`window.visualViewport`, falling back to `innerHeight`) and keeps recalculating while the on-screen keyboard opens:
the keyboard appears only after `focus()`, and iOS Safari and Android Chrome ≥ 108 shrink `visualViewport` but not
`innerHeight`. Every recalculation re-measures the form, which keeps growing after it opens (toolbar, captcha, reply
field). The placement (`inlineFormScrollTarget`): a form that fits is shown whole with a 32 px gap under it; a form
that does not fit but whose reply field and everything below it (hints, captcha, buttons) do fit shows those above the
gap and cuts the tabs at the top; only when even that does not fit is the field alone guaranteed. Once the keyboard has
opened — the viewport is no longer as tall as when the form opened — the gap is not pursued (`gap` is 0): on iOS the top
of the visible viewport is then the top of the screen, under the status bar, and the gap used to drag a form that was
already whole under the status bar with a second scroll. A whole form now stays where the pre-keyboard scroll put it; a
form cut by the keyboard is scrolled by exactly the cut.

### On-screen keyboard

The browser also scrolls the page to the focused field itself when the keyboard opens, racing our scroll; on iOS Safari
the result depended on where the form was on the screen. On touch devices (`(pointer: coarse)`) the reply field
therefore has to be out of the keyboard's way before `focus()` (`inlineFormBeforeKeyboardTarget`): the keyboard is
expected to take the share of the viewport learned from its last opening (`sessionStorage` `lor.keyboardShare`; a share
under 15 % is browser chrome, not a keyboard) or half of it. When the whole form fits above that edge, it is put right
above it — the place it keeps after the keyboard has opened, on a tablet in portrait the middle of the screen rather
than its top. When only the field fits above the edge, the form is left alone unless the field would end up under the
keyboard, and only then is it moved to the top. The move starts before `focus()` as an ease-out animation
(`easeOutCubic`) lasting 250–350 ms (`preKeyboardScrollDuration`): long enough to get the field out of the keyboard's
way within 80 ms, stretched further for smoothness at 60 Hz. As long as the viewport has the height it had at opening —
the keyboard has not opened yet, or has been dismissed again — the form is only kept out of the keyboard's way; a
dismissed keyboard does not move it back.

### Following the page scroll

Once the viewport has changed, the page scroll is followed as well (`watchPageScroll`): a scroll that has settled is
answered with a recalculation; while someone else is scrolling — the browser, `isForeignScroll` — our animation is
stopped and none is started; a scroll by the user (`touchmove`, `wheel`) stops the following.

## Image deletion in the edit form

The edit form of a topic (`edit.jsp`) shows every saved image with a «удалить» checkbox (`form.deleteImages`); the
marked images are deleted together with the rest of the edit by `EditTopicController` — that part needs no
JavaScript. Upload slots are the hidden `uploadedImages[i]` and the file input `images[i]` of the slot `i`
(`ImageTopicRequest`); a named slot — an already uploaded preview — has no file input. That is why the file parts
carry the slot index: without it the parts of the free slots do not line up with the slots, and the second image
uploaded after a preview replaced the first one instead of joining it.

Without JavaScript a slot freed by a marked image appears only after a server round (the preview re-renders the
form). With JavaScript `initImageDeletion` (`add-form.js`) keeps the number of free file inputs equal to
`freeImageSlots(limit, saved, checked, uploaded)` = `limit − uploaded − (saved − checked)`: it appends the pair
`uploadedImages[k]` + `images[k]` to the slot container (`.edit-image-slots`; `data-image-limit` and `data-accept`
come from the JSP) or removes the last free slots, the script-added ones first. `confirmImageDeletion` asks for a
confirmation in the `submitHandler` of `setupFormWithSpinner`, before the form is locked, unless nothing is marked
or the pressed button is `preview`. A row with a marked image is dimmed by CSS (`:has()`), without JavaScript.

## Tests

The maths and the watching are top-level functions (`visibleViewportRect`, `inlineFormScrollTarget`,
`inlineFormScrollTop`, `inlineFormBeforeKeyboardTarget`, `preKeyboardScrollDuration`, `keyboardShareOf`,
`knownKeyboardShare`, `rememberKeyboardShare`, `isForeignScroll`, `watchViewportResize`, `watchPageScroll`) covered by
`src/test/js/inline-form-scroll.test.js`; only the DOM measurements and the jQuery calls are left in `revealInlineForm`
itself. Desktop Chrome cannot emulate the on-screen keyboard: the touch flow is checked there by stubbing
`visualViewport` (`height`, `pageTop`) and dispatching synthetic `resize`/`scroll` events; how iOS Safari and Android
Chrome really scroll on focus has to be verified on a device.

The editor logic is covered by the JS tests; layout and DOM behaviour have no automated tests — verify those in a
browser against the dev server.

| Test | Checks |
|------|--------|
| `markup-editor-apply.test.js` | Applying the commands: inline markup, links, mentions, quotes, lists and code blocks in Markdown and LORCODE; the descriptions of the commands |
| `markup-editor-toggle.test.js` | Toggling the markup off: a command inside its own markers removes them; finding the markup that is already there; the cursor next to or inside a foreign marker changes nothing; a selection edge that cuts a pair, and the stuck-together inserted pair; bold + italic; the boundaries and nesting of LORCODE lists |
| `markup-editor-newline.test.js` | `editor.newline()`: continuing a list and leaving it in Markdown and LORCODE — leaving closes the LORCODE list with `[/list]` or only removes the marker; a plain line break; code blocks; a list typed from the toolbar button; inserted text |
| `markup-editor-keys.test.js` | The key handlers of `initMarkupToolbar`: Enter continues the list and replaces the browser's line break; the Enter of an input method being composed (`isComposing`, or Safari's `keyCode` 229) is left to it; a keyboard that does not report Enter in `keydown` continues the list from `beforeinput` |
| `markup-editor-loading.test.js` | Every page registers the `markup-editor` bundle — without it `initPreviewTabs` would never run |
| `markup-toolbar-observer.test.js` | `initMarkupToolbar` observes only the textarea with `ResizeObserver` |
| `inline-form-scroll.test.js` | The top-level functions of the autoscroll listed above |
| `edit-images.test.js` | The image deletion of the edit form: the free upload slot count (`freeImageSlots`, `imageSlotChange`), the submit confirmation (`confirmImageDeletion`) and `initImageDeletion` on a fake DOM — a slot is added on marking, removed on unmarking, indexed after the named slots |

How the tests are run and how they load `add-form.js` without the DOM is described in `doc/js-build.md` (JS tests and
Node).

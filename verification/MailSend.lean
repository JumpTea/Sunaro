import Lean

namespace MailSend

-- One account slot, one operation, from draft creation until evidence or explicit reset.
-- The revision distinguishes equal text entered twice. Payload fields are opaque identities.
structure Draft where
  revision : Nat
  account : Nat
  recipient : Nat
  subject : Nat
  body : Nat
  origin : Nat

inductive Channel where | chat | dialog
inductive Signal where | exactText | button | vague
inductive Explicit : Channel → Signal → Prop where
  | text : Explicit .chat .exactText
  | click : Explicit .dialog .button

inductive State where
  | editing (d : Draft)
  | seen (d : Draft) (c : Channel)
  | authorized (d : Draft)
  | reserved (d : Draft)
  | inFlight (d : Draft)
  | uncertain (d : Draft)
  | closed (d : Draft)

inductive Event where
  | change (d : Draft)
  | preview (d : Draft) (c : Channel) (complete : Bool)
  | confirm (d : Draft) (signal : Signal)
  | persist (d : Draft) (fresh : Bool)
  | invoke (d : Draft)
  | loseResult | finish | restart

-- Only effective transitions are listed. Rejected inputs stutter or invalidate the review.
-- fresh aggregates account/source/slot CAS, permissions and the successful UNKNOWN write.
inductive Step : State → Event → State → Prop where
  | edit {d next : Draft} (h : next.revision > d.revision) :
      Step (.editing d) (.change next) (.editing next)
  | amend {d next : Draft} {c} (h : next.revision > d.revision) :
      Step (.seen d c) (.change next) (.editing next)
  | revoke {d c} : Step (.seen d c) .restart (.editing d)
  | view {d c} : Step (.editing d) (.preview d c true) (.seen d c)
  | confirm {d c sig} (h : Explicit c sig) :
      Step (.seen d c) (.confirm d sig) (.authorized d)
  | reserve {d} : Step (.authorized d) (.persist d true) (.reserved d)
  | abort {d} : Step (.authorized d) .restart (.editing d)
  | invoke {d} : Step (.reserved d) (.invoke d) (.inFlight d)
  | crash {d} : Step (.reserved d) .restart (.uncertain d)
  | lost {d} : Step (.inFlight d) .loseResult (.uncertain d)
  | interrupted {d} : Step (.inFlight d) .restart (.uncertain d)
  | finish {d} : Step (.inFlight d) .finish (.closed d)
  | reload {d} : Step (.uncertain d) .restart (.uncertain d)
  | done {d} : Step (.closed d) .restart (.closed d)

-- Newest event first. Runs may be arbitrarily long.
inductive Run (start : State) : List Event → State → Prop where
  | nil : Run start [] start
  | add {log s e t} : Run start log s → Step s e t → Run start (e :: log) t

theorem sendRequiresReview {d initial log t}
    (r : Run (.editing initial) (.invoke d :: log) t) :
    ∃ c sig earlier, Explicit c sig ∧
      log = .persist d true :: .confirm d sig :: .preview d c true :: earlier ∧
      Run (.editing initial) earlier (.editing d) := by
  cases r with
  | add before sent =>
    cases sent
    cases before with
    | add approved saved =>
      cases saved
      cases approved with
      | add shown consent =>
        cases consent with
        | confirm h =>
          cases shown with
          | add prev displayed =>
            cases displayed
            exact ⟨_, _, _, h, rfl, prev⟩

theorem partialNeverEnables {s d c t} : ¬ Step s (.preview d c false) t := by
  intro h
  cases h

theorem vagueNeverAuthorizes {s d t} : ¬ Step s (.confirm d .vague) t := by
  intro h
  cases h with
  | confirm ok => cases ok

theorem editInvalidates {s d t old sig u} (edit : Step s (.change d) t) :
    ¬ Step t (.confirm old sig) u := by
  intro consent
  cases edit <;> cases consent

theorem staleAfterReview {new old : Draft} {c sig t} (diff : new.revision ≠ old.revision) :
    ¬ Step (.seen new c) (.confirm old sig) t := by
  intro h
  cases h
  exact diff rfl

theorem noFailedWrite {s d t} : ¬ Step s (.persist d false) t := by
  intro h
  cases h

def calls : List Event → Nat
  | [] => 0
  | .invoke _ :: rest => Nat.succ (calls rest)
  | _ :: rest => calls rest

-- The pre-invocation phases have spent zero calls, even after edits and restarts.
def bound (s : State) (n : Nat) : Prop :=
  match s with
  | .inFlight _ | .uncertain _ | .closed _ => n = 0 ∨ n = 1
  | _ => n = 0

theorem callBound {initial log t} (r : Run (.editing initial) log t) :
    bound t (calls log) := by
  induction r with
  | nil => rfl
  | add prev step ih =>
    cases step with
    | invoke => exact Or.inr (congrArg Nat.succ ih)
    | crash => exact Or.inl ih
    | _ => exact ih

theorem atMostOnce {initial log t} (r : Run (.editing initial) log t) :
    calls log = 0 ∨ calls log = 1 := by
  have h := callBound r
  cases t <;> first | exact h | exact Or.inl h

theorem unknownSurvivesRestarts {d log t} (r : Run (.uncertain d) log t) :
    t = .uncertain d ∧ calls log = 0 := by
  induction r with
  | nil => exact ⟨rfl, rfl⟩
  | add prev step ih =>
    obtain ⟨rfl, zero⟩ := ih
    cases step
    exact ⟨rfl, zero⟩

-- Non-vacuity: both confirmation channels allow a successful call.
theorem possible (d : Draft) (c : Channel) (sig : Signal) (ok : Explicit c sig) :
    Run (.editing d) [.finish, .invoke d, .persist d true, .confirm d sig, .preview d c true] (.closed d) :=
  .add (.add (.add (.add (.add .nil .view) (.confirm ok)) .reserve) .invoke) .finish

#print axioms sendRequiresReview
#print axioms partialNeverEnables
#print axioms vagueNeverAuthorizes
#print axioms editInvalidates
#print axioms staleAfterReview
#print axioms noFailedWrite
#print axioms atMostOnce
#print axioms unknownSurvivesRestarts
#print axioms possible
end MailSend

namespace MailSend

-- Mathematical counterpart of reviewedThrough. Pixel ranges are half-open.
structure Window where
  offset : Nat
  height : Nat

def advance (previous : Nat) (w : Window) : Nat :=
  if w.offset ≤ previous ∧ w.height > 0 then
    max previous (w.offset + w.height)
  else previous

def extent : List Window → Nat
  | [] => 0
  | w :: older => advance (extent older) w

def Visible (p : Nat) (windows : List Window) : Prop :=
  ∃ w, w ∈ windows ∧ w.offset ≤ p ∧ p < w.offset + w.height

theorem contiguous (ws : List Window) (p : Nat) (inside : p < extent ws) :
    Visible p ws := by
  induction ws with
  | nil => exact False.elim (Nat.not_lt_zero p inside)
  | cons w older ih =>
    have lift : p < extent older → Visible p (w :: older) := by
      intro h
      obtain ⟨v, mem, bounds⟩ := ih h
      exact ⟨v, List.Mem.tail _ mem, bounds⟩
    change p < advance (extent older) w at inside
    unfold advance at inside
    split at inside
    · rename_i adjacent
      cases Nat.lt_or_ge p (extent older) with
      | inl earlier => exact lift earlier
      | inr later =>
        refine ⟨w, List.Mem.head _, Nat.le_trans adjacent.left later, ?_⟩
        rw [Nat.max_def] at inside
        split at inside
        · exact inside
        · exact False.elim (Nat.not_lt_of_ge later inside)
    · exact lift inside

theorem dialogComplete {ws : List Window} {total : Nat} (ok : total ≤ extent ws) :
    ∀ p, p < total → Visible p ws :=
  fun p hp => contiguous ws p (Nat.lt_of_lt_of_le hp ok)

#print axioms contiguous
#print axioms dialogComplete
end MailSend

namespace WriterCheck
open MailSend

-- Address resolution and model generation have disjoint authority.
structure Proposal where
  subject : Nat
  body : Nat

def applyProposal (d : Draft) (p : Proposal) : Draft :=
  { d with revision := d.revision + 1, subject := p.subject, body := p.body }

theorem fixedAuthority (d : Draft) (p : Proposal) :
    (applyProposal d p).recipient = d.recipient ∧
    (applyProposal d p).account = d.account ∧
    (applyProposal d p).origin = d.origin := ⟨rfl, rfl, rfl⟩

theorem proposalRevokesReview (d : Draft) (p : Proposal) (c : Channel) :
    Step (.seen d c) (.change (applyProposal d p)) (.editing (applyProposal d p)) :=
  Step.amend (Nat.lt_succ_self _)

def resolve (candidates : List Nat) : Option Nat :=
  match candidates with
  | [address] => some address
  | _ => none

theorem uniqueOnly (xs : List Nat) (a : Nat) (h : resolve xs = some a) :
    xs = [a] := by
  cases xs with
  | nil => cases h
  | cons head tail =>
    cases tail with
    | nil =>
      change some head = some a at h
      cases h
      rfl
    | cons => cases h
theorem unseenCannotConfirm (d : Draft) (s : Signal) (next : State) :
    ¬ Step (.editing d) (.confirm d s) next := by
  intro h
  cases h

#print axioms fixedAuthority
#print axioms proposalRevokesReview
#print axioms uniqueOnly
#print axioms unseenCannotConfirm
end WriterCheck

namespace IntentCheck
open MailSend WriterCheck

-- The model's output is projected into this sum before it reaches local tools.
inductive Choice where
  | talk | read (index : Nat) | draft (proposal : Proposal) | invalid

structure Snapshot where
  grant : Nat
  session : Nat
  version : Nat
  deriving DecidableEq

def gate (before now : Snapshot) (online : Bool) (choice : Choice) : Choice :=
  if before = now ∧ online = true then choice else .invalid

theorem staleRejected {before now : Snapshot} (changed : before ≠ now)
    (online : Bool) (choice : Choice) : gate before now online choice = .invalid := by
  unfold gate
  split
  · rename_i h
    exact False.elim (changed h.left)
  · rfl

theorem revokedRejected (before now : Snapshot) (choice : Choice) :
    gate before now false choice = .invalid := by
  unfold gate
  split
  · rename_i h
    cases h.right
  · rfl

def events (d : Draft) : List Choice → List Event
  | [] => []
  | .draft p :: xs => .change (applyProposal d p) :: events d xs
  | _ :: xs => events d xs

theorem noModelApproval (d target : Draft) (s : Signal) (choices : List Choice) :
    Event.confirm target s ∉ events d choices := by
  induction choices with
  | nil => intro h; cases h
  | cons c xs ih =>
    cases c with
    | draft p =>
      intro h
      cases h with
      | tail _ rest => exact ih rest
    | _ => exact ih

theorem noModelInvocation (d target : Draft) (choices : List Choice) :
    Event.invoke target ∉ events d choices := by
  induction choices with
  | nil => intro h; cases h
  | cons c xs ih =>
    cases c with
    | draft p =>
      intro h
      cases h with
      | tail _ rest => exact ih rest
    | _ => exact ih

def selectIndex (ordinal size : Nat) : Option Nat :=
  if 0 < ordinal ∧ ordinal ≤ size then some (ordinal - 1) else none

theorem readInRange {ordinal size index : Nat} (selected : selectIndex ordinal size = some index) :
    index < size := by
  unfold selectIndex at selected
  split at selected
  · rename_i h
    cases selected
    exact Nat.lt_of_lt_of_le (Nat.sub_lt h.left (Nat.zero_lt_succ 0)) h.right
  · cases selected

#print axioms staleRejected
#print axioms revokedRejected
#print axioms noModelApproval
#print axioms noModelInvocation
#print axioms readInRange
end IntentCheck

namespace NextLetter

inductive Status where
  | openDraft | unknown | rejected | accepted | checkedSent
  deriving DecidableEq

structure Record where
  status : Status
  revision : Nat
  payload : Nat

-- Compare-and-swap of a completed slot for a distinct letter. All address, account
-- and in-flight guards are folded into ready. An ordinary edit is a different path.
def start (slot : Record) (expected payload : Nat) (ready : Bool) : Option Record :=
  if (slot.status = .accepted ∨ slot.status = .checkedSent) ∧
      slot.revision = expected ∧ payload ≠ slot.payload ∧ ready = true then
    some ⟨.openDraft, slot.revision + 1, payload⟩
  else none

theorem unknownPreserved (slot : Record) (expected payload : Nat) (ready : Bool)
    (pending : slot.status = .unknown) : start slot expected payload ready = none := by
  unfold start
  split
  · rename_i ok
    rw [pending] at ok
    cases ok.left with
    | inl h => cases h
    | inr h => cases h
  · rfl

theorem noReplay (slot : Record) (expected : Nat) (ready : Bool) :
    start slot expected slot.payload ready = none := by
  unfold start
  split
  · rename_i ok
    exact False.elim (ok.right.right.left rfl)
  · rfl

theorem consumedOnce {slot next : Record} {expected payload : Nat} {ready : Bool}
    (ok : start slot expected payload ready = some next) (another : Nat) :
    start next expected another true = none := by
  unfold start at ok
  split at ok
  · cases ok
    unfold start
    split
    · rename_i h
      cases h.left with
      | inl h => cases h
      | inr h => cases h
    · rfl
  · cases ok

theorem newLetterPossible :
    start ⟨.accepted, 0, 10⟩ 0 11 true = some ⟨.openDraft, 1, 11⟩ := by rfl

#print axioms unknownPreserved
#print axioms noReplay
#print axioms consumedOnce
#print axioms newLetterPossible
end NextLetter

namespace NimConversation

/-- A date edit or a switch to a fresh draft creates a distinct revision. -/
structure Draft where
  revision : Nat
  reviewed : Option Nat
  decidingDate : Bool
  replacing : Bool

def allowed (d : Draft) (actionRevision : Nat) : Bool :=
  if d.decidingDate = false ∧ d.replacing = false ∧ d.reviewed = some d.revision ∧
    actionRevision = d.revision then true else false

def revise (d : Draft) : Draft := ⟨d.revision + 1, none, false, false⟩

theorem undecidedDate (d : Draft) (r : Nat) (h : d.decidingDate = true) :
    allowed d r = false := by
  unfold allowed
  split
  · rename_i ok
    have bad := h.symm.trans ok.left
    cases bad
  · rfl

theorem switching (d : Draft) (r : Nat) (h : d.replacing = true) :
    allowed d r = false := by
  unfold allowed
  split
  · rename_i ok
    have bad := h.symm.trans ok.right.left
    cases bad
  · rfl

theorem changedNeedsPreview (d : Draft) (r : Nat) :
    allowed (revise d) r = false := by
  unfold allowed
  split
  · rename_i ok
    cases ok.right.right.left
  · rfl

theorem oldButtonExpires (d : Draft) :
    allowed { revise d with reviewed := some (d.revision + 1) } d.revision = false := by
  unfold allowed
  split
  · rename_i ok
    exact False.elim (Nat.ne_of_lt (Nat.lt_succ_self d.revision) ok.right.right.right)
  · rfl

inductive Call where
  | waiting
  | connected (start : Nat)
  | ended

def connect (c : Call) (time : Nat) : Call :=
  match c with
  | .waiting => .connected time
  | other => other

def finish (c : Call) (now : Nat) : Call × Option (Option Nat) :=
  match c with
  | .waiting => (.ended, some none)
  | .connected start => (.ended, some (some (now - start)))
  | .ended => (.ended, none)

theorem noTimeBeforeReady (t : Nat) : (finish .waiting t).2 = some none := by rfl
theorem resumeKeepsStart (start t : Nat) : connect (.connected start) t = .connected start := by rfl
theorem noSecondRecord (c : Call) (t u : Nat) :
    (finish (finish c t).1 u).2 = none := by cases c <;> rfl
theorem cannotReconnect (t : Nat) : connect .ended t = .ended := by rfl

#print axioms undecidedDate
#print axioms switching
#print axioms changedNeedsPreview
#print axioms oldButtonExpires
#print axioms noTimeBeforeReady
#print axioms resumeKeepsStart
#print axioms noSecondRecord
#print axioms cannotReconnect
end NimConversation

namespace InlineSpeech

inductive Intent where
  | edit
  | pause
  | send

structure State where
  attempt : Nat
  listening : Bool
  intent : Intent

private def equalId : Nat → Nat → Bool
  | 0, 0 => true
  | n+1, k+1 => equalId n k
  | _, _ => false

def finish (s : State) (id : Nat) (valid visible confirmsMail : Bool) : State × Bool :=
  if s.listening && equalId s.attempt id then
    ({ s with listening := false }, match s.intent with
      | .send => valid && visible && !confirmsMail
      | _ => false)
  else (s, false)

private theorem both (x y : Bool) (h : (x && y) = true) : x = true ∧ y = true := by
  cases x <;> cases y <;> first | contradiction | exact ⟨rfl,rfl⟩

private theorem same (n k : Nat) (ok : (equalId n k) = true) : n = k := by
  induction n generalizing k with
  | zero => cases k <;> first | rfl | contradiction
  | succ n ih =>
    cases k with
    | zero => contradiction
    | succ k => exact congrArg Nat.succ (ih k ok)

theorem noAutomaticSend (s : State) (id : Nat) (v f m : Bool)
    (ok : (finish s id v f m).2 = true) :
    s.intent = .send ∧ s.attempt = id ∧ s.listening = true ∧ v = true ∧ f = true ∧ m = false := by
  unfold finish at ok
  split at ok
  · rename_i current
    have c := both _ _ current
    have eq : s.attempt = id := same _ _ c.2
    cases h : s.intent <;> rw [h] at ok
    · contradiction
    · contradiction
    · have a := both (v && f) (!m) ok
      have b := both v f a.1
      have last := a.2
      cases m
      · exact ⟨rfl, eq, c.1, b.1, b.2, rfl⟩
      · contradiction
  · contradiction

theorem noMailByVoice (s : State) (id : Nat) (v f : Bool) :
    (finish s id v f true).2 = false := by
  cases e : (finish s id v f true).2 with
  | false => rfl
  | true => have fail := (noAutomaticSend s id v f true e).2.2.2.2.2
            contradiction

theorem pausedOrEdited (s : State) (id : Nat) (v f m : Bool) (h : s.intent ≠ .send) :
    (finish s id v f m).2 = false := by
  cases e : (finish s id v f m).2 with
  | false => rfl
  | true => exact False.elim (h (noAutomaticSend s id v f m e).1)

theorem lateCallback (s : State) (id : Nat) (v f m : Bool) (old : s.attempt ≠ id) :
    finish s id v f m = (s, false) := by
  unfold finish
  split
  · rename_i ok
    exact False.elim (old (same _ _ (both _ _ ok).2))
  · rfl

theorem duplicate (s : State) (id : Nat) (v f m : Bool) :
    (finish (finish s id v f m).1 id v f m).2 = false := by
  cases h : (s.listening && equalId s.attempt id)
  · have bad : finish s id v f m = (s, false) := by unfold finish; rw [h]; rfl
    rw [bad]; exact congrArg Prod.snd bad
  · unfold finish
    rw [h]
    rfl

#print axioms noAutomaticSend
#print axioms noMailByVoice
#print axioms pausedOrEdited
#print axioms lateCallback
#print axioms duplicate
end InlineSpeech

namespace MailSendHardening

-- RemoteDraft.UNKNOWN: an edit attempt cannot clear the unknown remote outcome,
-- and the slot remains ineligible for re-upload.
inductive RemoteDraft where
  | none
  | refused
  | unknown
  deriving DecidableEq

structure RemoteSlot where
  draft : RemoteDraft
  revision : Nat
  payload : Nat

def canUpload (slot : RemoteSlot) : Bool :=
  match slot.draft with
  | .none => true
  | .refused => true
  | .unknown => false

def editDraft (slot : RemoteSlot) (payload : Nat) : RemoteSlot :=
  match slot.draft with
  | .unknown => slot
  | _ => { slot with draft := .none, revision := slot.revision + 1, payload := payload }

theorem remoteUnknownSurvivesEdit (slot : RemoteSlot) (payload : Nat)
    (unknown : slot.draft = .unknown) :
    editDraft slot payload = slot ∧ canUpload (editDraft slot payload) = false ∧
      canUpload slot = false := by
  have same : editDraft slot payload = slot := by
    unfold editDraft
    rw [unknown]
  rw [same]
  refine ⟨rfl, ?_, ?_⟩
  · unfold canUpload
    rw [unknown]
  · unfold canUpload
    rw [unknown]

#print axioms remoteUnknownSurvivesEdit

-- Phone Intent handoff model: opening maps/calendar/clock/SMS/dialer is only a
-- launched handoff and never completes a send, save, or dial.
inductive HandoffApp where
  | maps
  | calendar
  | clock
  | sms
  | dialer

structure PhoneHandoffState where
  opened : Option HandoffApp
  sent : Bool
  saved : Bool
  dialed : Bool

def initialPhone : PhoneHandoffState :=
  { opened := none, sent := false, saved := false, dialed := false }

def launchApp (s : PhoneHandoffState) (app : HandoffApp) : PhoneHandoffState :=
  { s with opened := some app }

def launchApps : PhoneHandoffState → List HandoffApp → PhoneHandoffState
  | s, [] => s
  | s, app :: rest => launchApps (launchApp s app) rest

private theorem launchAppsNeverCompletes (s : PhoneHandoffState) (apps : List HandoffApp)
    (h : s.sent = false ∧ s.saved = false ∧ s.dialed = false) :
    (launchApps s apps).sent = false ∧
    (launchApps s apps).saved = false ∧
    (launchApps s apps).dialed = false := by
  induction apps generalizing s with
  | nil => exact h
  | cons app rest ih =>
      exact ih (launchApp s app) h

theorem phoneHandoffNeverCompletes (apps : List HandoffApp) :
    (launchApps initialPhone apps).sent = false ∧
    (launchApps initialPhone apps).saved = false ∧
    (launchApps initialPhone apps).dialed = false :=
  launchAppsNeverCompletes initialPhone apps ⟨rfl, rfl, rfl⟩

#print axioms phoneHandoffNeverCompletes

-- Add-to-calendar email model: an old meeting snapshot cannot be handed off
-- after expiry, an account version change, or account pause.
structure MeetingSnapshot where
  start : Nat
  accountVersion : Nat
  mailVersion : Nat

structure MeetingContext where
  now : Nat
  accountVersion : Nat
  mailVersion : Nat
  paused : Bool

def MeetingCurrent (snap : MeetingSnapshot) (ctx : MeetingContext) : Prop :=
  ctx.now < snap.start ∧
  snap.accountVersion = ctx.accountVersion ∧
  snap.mailVersion = ctx.mailVersion ∧
  ctx.paused = false

theorem expiredMeetingNoHandoff (snap : MeetingSnapshot) (ctx : MeetingContext)
    (expired : ¬ ctx.now < snap.start) : ¬ MeetingCurrent snap ctx := by
  intro ok
  exact expired ok.1

theorem changedAccountVersionNoHandoff (snap : MeetingSnapshot) (ctx : MeetingContext)
    (changed : snap.accountVersion ≠ ctx.accountVersion) : ¬ MeetingCurrent snap ctx := by
  intro ok
  exact changed ok.2.1

theorem pausedAccountNoHandoff (snap : MeetingSnapshot) (ctx : MeetingContext)
    (paused : ctx.paused = true) : ¬ MeetingCurrent snap ctx := by
  intro ok
  have unpaused := ok.2.2.2
  rw [paused] at unpaused
  cases unpaused

#print axioms expiredMeetingNoHandoff
#print axioms changedAccountVersionNoHandoff
#print axioms pausedAccountNoHandoff

-- Today's brief model: brief generation only reads calendar/mail/tasks and
-- suggests; it never triggers an invoke/send or upload/handoff effect.
inductive BriefEffect where
  | readCalendar
  | readMail
  | readTasks
  | suggest
  | handoff
  | invokeSend
  | upload

inductive BriefTrace : List BriefEffect → Prop where
  | nil : BriefTrace []
  | calendar {rest} : BriefTrace rest → BriefTrace (.readCalendar :: rest)
  | mail {rest} : BriefTrace rest → BriefTrace (.readMail :: rest)
  | tasks {rest} : BriefTrace rest → BriefTrace (.readTasks :: rest)
  | suggest {rest} : BriefTrace rest → BriefTrace (.suggest :: rest)

theorem briefNeverInvokesSend (effects : List BriefEffect) (trace : BriefTrace effects) :
    BriefEffect.invokeSend ∉ effects := by
  induction trace with
  | nil =>
      intro mem
      cases mem
  | calendar _ ih =>
      intro mem
      cases mem with
      | tail _ rest => exact ih rest
  | mail _ ih =>
      intro mem
      cases mem with
      | tail _ rest => exact ih rest
  | tasks _ ih =>
      intro mem
      cases mem with
      | tail _ rest => exact ih rest
  | suggest _ ih =>
      intro mem
      cases mem with
      | tail _ rest => exact ih rest

#print axioms briefNeverInvokesSend

-- Third-tier model: enabling tier three never opens watchesHome/outbound;
-- downgrading below tier three revokes reflects; switching provider/account
-- always clears useConnectedModel.
structure TierSettings where
  level : Nat
  watchesHome : Bool
  outbound : Bool
  reflects : Bool
  useConnectedModel : Bool
  provider : Nat
  account : Nat

def enableThirdTier (s : TierSettings) : TierSettings :=
  { s with level := 2 }

theorem thirdTierNoAutoOpen (s : TierSettings) :
    (enableThirdTier s).watchesHome = s.watchesHome ∧
    (enableThirdTier s).outbound = s.outbound := ⟨rfl, rfl⟩

def setTierLevel (s : TierSettings) (level : Nat) : TierSettings :=
  if level < 2 then
    { s with level := level, reflects := false }
  else
    { s with level := level }

theorem downgradeRevokesReflects (s : TierSettings) (level : Nat)
    (downgrade : level < 2) :
    (setTierLevel s level).reflects = false := by
  unfold setTierLevel
  rw [if_pos downgrade]

def switchProviderOrAccount (s : TierSettings) (provider account : Nat) : TierSettings :=
  if provider ≠ s.provider ∨ account ≠ s.account then
    { s with provider := provider, account := account, useConnectedModel := false }
  else
    s

theorem switchIdentityClearsConnectedModel (s : TierSettings) (provider account : Nat)
    (changed : provider ≠ s.provider ∨ account ≠ s.account) :
    (switchProviderOrAccount s provider account).useConnectedModel = false := by
  unfold switchProviderOrAccount
  rw [if_pos changed]

#print axioms thirdTierNoAutoOpen
#print axioms downgradeRevokesReflects
#print axioms switchIdentityClearsConnectedModel

-- Cloud voice routing model: only the exact official origin+path chooses
-- openaiRealtime; third-party compatible endpoints stay on compatHttp; and
-- missing credentials fall back to local only when autoFallbackSystem is true.
inductive VoiceTransport where
  | openaiRealtime
  | compatHttp
  | blocked

structure VoiceEndpoint where
  origin : Nat
  path : Nat
  officialOrigin : Nat
  officialPath : Nat
  thirdPartyCompatible : Bool

def endpointTransport (e : VoiceEndpoint) : VoiceTransport :=
  if e.origin = e.officialOrigin ∧ e.path = e.officialPath then
    .openaiRealtime
  else
    match e.thirdPartyCompatible with
    | true => .compatHttp
    | false => .blocked

theorem onlyOfficialEndpointUsesRealtime (e : VoiceEndpoint) :
    endpointTransport e = .openaiRealtime ↔
      (e.origin = e.officialOrigin ∧ e.path = e.officialPath) := by
  unfold endpointTransport
  split
  · rename_i official
    exact ⟨fun _ => official, fun _ => rfl⟩
  · rename_i notOfficial
    constructor
    · intro realtime
      exfalso
      cases compat : e.thirdPartyCompatible with
      | true =>
          rw [compat] at realtime
          cases realtime
      | false =>
          rw [compat] at realtime
          cases realtime
    · intro official
      exact False.elim (notOfficial official)

theorem thirdPartyCompatStaysCompatHttp (e : VoiceEndpoint)
    (compat : e.thirdPartyCompatible = true)
    (notOfficial : ¬ (e.origin = e.officialOrigin ∧ e.path = e.officialPath)) :
    endpointTransport e = .compatHttp := by
  unfold endpointTransport
  rw [if_neg notOfficial]
  rw [compat]

inductive VoiceDestination where
  | local
  | cloud
  | blocked

def chooseVoiceDestination (cloud hasKey autoFallbackSystem : Bool) : VoiceDestination :=
  match cloud with
  | false => .local
  | true =>
      match hasKey with
      | true => .cloud
      | false =>
          match autoFallbackSystem with
          | true => .local
          | false => .blocked

theorem noCredentialFallbackOnlyWhenAllowed (autoFallbackSystem : Bool) :
    (chooseVoiceDestination true false autoFallbackSystem = .local ↔
        autoFallbackSystem = true) ∧
    chooseVoiceDestination true false false = .blocked := by
  constructor
  · cases autoFallbackSystem with
    | true => exact ⟨fun _ => rfl, fun _ => rfl⟩
    | false =>
        constructor
        · intro h
          cases h
        · intro h
          cases h
  · rfl

#print axioms onlyOfficialEndpointUsesRealtime
#print axioms thirdPartyCompatStaysCompatHttp
#print axioms noCredentialFallbackOnlyWhenAllowed

end MailSendHardening

namespace ConnectorSafety

-- 1. MCP approval model: write/high-risk calls require an unconsumed token bound to
-- the exact server, tool and argument hash; consumption makes it unusable again.
inductive McpRisk where
  | read
  | write
  | highRisk

structure McpCall where
  server : Nat
  tool : Nat
  argsHash : Nat
  risk : McpRisk

structure McpToken where
  server : Nat
  tool : Nat
  argsHash : Nat
  consumed : Bool

def McpTokenMatches (call : McpCall) (token : McpToken) : Prop :=
  token.consumed = false ∧
  token.server = call.server ∧
  token.tool = call.tool ∧
  token.argsHash = call.argsHash

instance mcpTokenMatchesDecidable (call : McpCall) (token : McpToken) :
    Decidable (McpTokenMatches call token) := by
  unfold McpTokenMatches
  infer_instance

def mcpDecision (call : McpCall) (token : Option McpToken) : Bool :=
  match call.risk with
  | .read => true
  | .write =>
      match token with
      | none => false
      | some t => if McpTokenMatches call t then true else false
  | .highRisk =>
      match token with
      | none => false
      | some t => if McpTokenMatches call t then true else false

theorem mcpWriteRequiresToken (call : McpCall)
    (risk : call.risk = .write ∨ call.risk = .highRisk) :
    mcpDecision call none = false := by
  unfold mcpDecision
  rcases risk with h | h <;> rw [h]

theorem mcpTamperedArgsRejected (call : McpCall) (token : McpToken)
    (tampered : token.argsHash ≠ call.argsHash ∨ token.tool ≠ call.tool ∨
      token.server ≠ call.server) :
    ¬ McpTokenMatches call token ∧
      ((call.risk = .write ∨ call.risk = .highRisk) →
        mcpDecision call (some token) = false) := by
  have noMatch : ¬ McpTokenMatches call token := by
    intro matched
    rcases tampered with h | h | h
    · exact h matched.2.2.2
    · exact h matched.2.2.1
    · exact h matched.2.1
  refine ⟨noMatch, ?_⟩
  intro risk
  unfold mcpDecision
  rcases risk with h | h
  · simp only [h]
    rw [if_neg noMatch]
  · simp only [h]
    rw [if_neg noMatch]

theorem mcpTokenSingleUse (call : McpCall) (token : McpToken)
    (used : token.consumed = true) :
    ¬ McpTokenMatches call token ∧
      ((call.risk = .write ∨ call.risk = .highRisk) →
        mcpDecision call (some token) = false) := by
  have noMatch : ¬ McpTokenMatches call token := by
    intro matched
    have consumed := matched.1
    rw [used] at consumed
    cases consumed
  refine ⟨noMatch, ?_⟩
  intro risk
  unfold mcpDecision
  rcases risk with h | h
  · simp only [h]
    rw [if_neg noMatch]
  · simp only [h]
    rw [if_neg noMatch]

#print axioms mcpWriteRequiresToken
#print axioms mcpTamperedArgsRejected
#print axioms mcpTokenSingleUse

-- 2. Remote PC bridge security model: revoked sessions reject every action,
-- host fingerprint mismatch revokes and clears approval, and approval-required
-- actions need an approval bound to both host and action digest.
inductive RemoteSession where
  | active
  | revoked

structure RemoteApproval where
  host : Nat
  actionDigest : Nat

structure RemoteState where
  session : RemoteSession
  hostFingerprint : Nat
  approval : Option RemoteApproval

inductive RemoteAction where
  | read (digest : Nat)
  | write (digest : Nat)
  | approvalRequired (digest : Nat)

def remoteAllowed (s : RemoteState) (host : Nat) (action : RemoteAction) : Bool :=
  match s.session with
  | .revoked => false
  | .active =>
      match action with
      | .read _ => true
      | .write _ => true
      | .approvalRequired digest =>
          match s.approval with
          | none => false
          | some ap =>
              if ap.host = host ∧ ap.actionDigest = digest then true else false

theorem remotePcRevokedBlocksAll (s : RemoteState) (host : Nat) (action : RemoteAction)
    (revoked : s.session = .revoked) :
    remoteAllowed s host action = false := by
  unfold remoteAllowed
  rw [revoked]

def reconnectRemote (s : RemoteState) (host : Nat) : RemoteState :=
  if host = s.hostFingerprint then s
  else { s with session := .revoked, approval := none }

theorem remotePcHostMismatchRevokes (s : RemoteState) (host : Nat)
    (mismatch : host ≠ s.hostFingerprint) :
    (reconnectRemote s host).session = .revoked ∧
      (reconnectRemote s host).approval = none := by
  unfold reconnectRemote
  rw [if_neg mismatch]
  exact ⟨rfl, rfl⟩

def RemoteApprovalMatches (s : RemoteState) (host digest : Nat) : Prop :=
  ∃ ap, s.approval = some ap ∧ ap.host = host ∧ ap.actionDigest = digest

theorem remotePcWriteRequiresMatchingApproval (s : RemoteState) (host digest : Nat)
    (missing : ¬ RemoteApprovalMatches s host digest) :
    remoteAllowed s host (.approvalRequired digest) = false := by
  unfold remoteAllowed
  cases hs : s.session with
  | revoked => rfl
  | active =>
      cases hap : s.approval with
      | none => rfl
      | some ap =>
          have notMatch : ¬ (ap.host = host ∧ ap.actionDigest = digest) := by
            intro matched
            exact missing ⟨ap, hap, matched.1, matched.2⟩
          dsimp only
          rw [if_neg notMatch]

#print axioms remotePcRevokedBlocksAll
#print axioms remotePcHostMismatchRevokes
#print axioms remotePcWriteRequiresMatchingApproval

-- 3. Proxy mailbox vs personal sending account isolation: unconfirmed routes
-- stay on their origin identity and never silently switch to the other one.
inductive MailIdentity where
  | proxy
  | personal

def routeFromProxy : Bool → MailIdentity
  | true => .personal
  | false => .proxy

def routeFromPersonal : Bool → MailIdentity
  | true => .proxy
  | false => .personal

theorem proxyCannotSilentlySendAsPersonal (confirmedSwitch : Bool)
    (unconfirmed : confirmedSwitch = false) :
    routeFromProxy confirmedSwitch ≠ .personal := by
  unfold routeFromProxy
  rw [unconfirmed]
  intro h
  cases h

theorem personalCannotSilentlySendAsProxy (confirmedSwitch : Bool)
    (unconfirmed : confirmedSwitch = false) :
    routeFromPersonal confirmedSwitch ≠ .proxy := by
  unfold routeFromPersonal
  rw [unconfirmed]
  intro h
  cases h

#print axioms proxyCannotSilentlySendAsPersonal
#print axioms personalCannotSilentlySendAsProxy

-- 4. Cross-device E2E sync privacy filter: payloads carrying plaintext mail
-- bodies or secrets/auth codes are rejected and never enter the sync outbox.
inductive PrivacyMarker where
  | plaintextMailBody
  | secretKey
  | authCode
  | metadata

def privacyFilter : List PrivacyMarker → Bool
  | [] => true
  | .plaintextMailBody :: _ => false
  | .secretKey :: _ => false
  | .authCode :: _ => false
  | .metadata :: rest => privacyFilter rest

def syncOutboxEnqueue (payload : List PrivacyMarker) : Option (List PrivacyMarker) :=
  if privacyFilter payload then some payload else none

private theorem privacyFilterRejectsMembership (ms : List PrivacyMarker)
    (m : PrivacyMarker) (mem : m ∈ ms) (bad : m ≠ .metadata) :
    privacyFilter ms = false := by
  induction ms with
  | nil => cases mem
  | cons head tail ih =>
      cases mem with
      | head =>
          cases m with
          | plaintextMailBody => rfl
          | secretKey => rfl
          | authCode => rfl
          | metadata => exact False.elim (bad rfl)
      | tail _ rest =>
          cases head with
          | plaintextMailBody => rfl
          | secretKey => rfl
          | authCode => rfl
          | metadata => exact ih rest

theorem syncRejectsPlaintextMailBody (payload : List PrivacyMarker)
    (contains : PrivacyMarker.plaintextMailBody ∈ payload) :
    privacyFilter payload = false ∧ syncOutboxEnqueue payload = none := by
  have rejected := privacyFilterRejectsMembership payload .plaintextMailBody contains
    (by intro h; cases h)
  constructor
  · exact rejected
  · unfold syncOutboxEnqueue
    rw [rejected]
    rfl

theorem syncRejectsSecrets (payload : List PrivacyMarker)
    (contains : PrivacyMarker.secretKey ∈ payload ∨
      PrivacyMarker.authCode ∈ payload) :
    privacyFilter payload = false ∧ syncOutboxEnqueue payload = none := by
  have rejected : privacyFilter payload = false := by
    rcases contains with h | h
    · exact privacyFilterRejectsMembership payload .secretKey h (by intro e; cases e)
    · exact privacyFilterRejectsMembership payload .authCode h (by intro e; cases e)
  constructor
  · exact rejected
  · unfold syncOutboxEnqueue
    rw [rejected]
    rfl

#print axioms syncRejectsPlaintextMailBody
#print axioms syncRejectsSecrets

-- 5. Persistent concurrent workflow security model: unknown steps block retry
-- or recovery, and changing a pending step's parameter hash clears old approval.
inductive WorkflowStatus where
  | pendingApproval
  | approved
  | unknown
  | completed

structure Workflow where
  status : WorkflowStatus
  paramHash : Nat
  approval : Option Nat

def workflowRetry (w : Workflow) : Bool :=
  match w.status with
  | .unknown => false
  | _ => true

theorem workflowUnknownBlocksRetry (w : Workflow) (unknown : w.status = .unknown) :
    workflowRetry w = false := by
  unfold workflowRetry
  rw [unknown]

def changeWorkflowParams (w : Workflow) (newHash : Nat) : Workflow :=
  if newHash = w.paramHash then w
  else { w with paramHash := newHash, approval := none }

theorem workflowParamChangeClearsApproval (w : Workflow) (newHash : Nat)
    (changed : newHash ≠ w.paramHash) :
    (changeWorkflowParams w newHash).approval = none := by
  unfold changeWorkflowParams
  rw [if_neg changed]

#print axioms workflowUnknownBlocksRetry
#print axioms workflowParamChangeClearsApproval

end ConnectorSafety

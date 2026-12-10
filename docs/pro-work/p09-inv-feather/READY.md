# P09 inverted Rectangle Feather — fixture correction pending qualification

Status: **CORRECTED_SOURCE_BINDING_CLEAR**. This is not READY for integration.

Assignment #251 comment7603248020. Evidence reuse instruction7603236919 applies.

First scope48670534872 remains failed: exactly four positive Feather methods passed on each API; all four new inversion methods failed the same incorrect idle semantics assertion at line2113. JUnit errors=1 is a separate success-summary diagnostic, retained. Full exact-source/signature/installation/completion provenance and raw outcomes are in FIRST_FAILURE.json; original configs and input proof retained.

Corrected application `79bc20e2993a71987411e9a6b2a923bf7bc7875f`, tree `9535cf5ed3343bb6598ba5d93abe2b2f3bc7da9c`, sole parentc32265a19184344d821f5b532138065dc0eb2ade. Only one assertion plus its explanatory comment changed. DockChip omits Selected in its idle state; the test now asserts that absence after a physical Invert action and exact expected normal-mask commit.

Private check `15ff67a437e72cecd61cf7c591b8f3cb01dd6459`, tree `bfb3088be19e2a8ba61b2642f0ccf60206928645`, sole parent corrected app. It selects only the four invertedFeather methods. Six runners unchanged. Not dispatched yet. Root and independent full-tree/selector/binding review CLEAR.

Carry four positive Feather method passes from48670534872 at appc322/checkF0b5. Their helper and all inputs/production bytes are unchanged. Keep hard-mask and prior #338/#334/#332/#328 evidence separately. No pixel, memory, ownership or lifecycle bound changed.

Sol integrates after scoped qualification and the serial Standard/exact-merge gates. Handset APK remains held.

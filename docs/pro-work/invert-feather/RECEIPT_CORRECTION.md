# Prior #392 receipt-pointer correction

Astra requested this correction in [7664872553](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7664872553).

- **Actual #392 merge receipt:** [7664786490](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7664786490).
- **Historical opening/active Standard receipt:** [7664701170](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7664701170).

The prior interval's JSON coordination pointer retained the opening receipt while the actual-merge record and prose used the final receipt. The new interval's priorEvidence.positiveP04.actualMergeReceipt and base.actual392Receipt explicitly point to7664786490. Preserve7664701170 only under historicalOpeningReceipt. All old immutable records, original scoped receipts and failures remain unchanged.

Actual source binding remains8cdcfdf5f23244230c5f678d928ea83505b08523, treec73d5b6f33f841656ea73760a74614a2f79f9756, ordered parents6135064543801368244e850dba268bcdd4e3bd84 / cbe3719e2abc1c13ee066bb7539ad84746baf94a. Sol's Standard49058516269/verify150904316073/syntheticd6040832fc172d150e7fe36ba71d12c180fb91dc/artifact16652523910 SHA2562d182cd9ddfff641bd5609c451346079048beb975b0dfff46dc3b26fa7d8b14f is attributed to the actual receipt, not a new Pro CI read. No repeated gate, artifact read or PR follows from this metadata correction.

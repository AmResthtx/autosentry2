# MoS2 (solid-particle) additive compatibility with the Ford 7.3L Power Stroke HEUI oil system

Method note: findings come from web-search result summaries only. Every WebFetch of the primary pages (bobistheoilguy.com, dieselworldmag.com, dieselhub.com, ford-trucks.com) failed because those hosts are outside the session's allowed network domains, so no page was read in full. Those hosts must be allowed in the session's network settings before the pages can be fetched. Forum posts are anecdotes. Vendor pages are marketing.

## 1. HEUI oil pressures, screens/filters, critical clearances on the 7.3L

### Takeaway
The 7.3L uses engine oil as the hydraulic medium: the HPOP supplies oil, the IPR regulates it, and each injector's intensifier piston multiplies it about 7:1. Stock oil pressure is roughly 450-3,000 psi, giving up to about 21,000 psi at the nozzle. A screen sits in the HPOP reservoir/gasket path. I found no micron rating for it and no published intensifier piston clearance.

### Cited Findings
- The IPR varies high-pressure oil output between about 450 and 3,000 psi in stock form. Another source gives the low end as 480 psi, so the figure varies by source — [DieselHub / Drivingline / ford-trucks results via search](https://www.drivingline.com/articles/performance-roadblocks-of-the-73l-power-stroke/)
- Sources describe a 7:1 intensifier ratio, so 3,000 psi of oil makes about 21,000 psi of fuel. Hybrid injectors use roughly 5:1 to 6:1 (about 15,000-18,000 psi) — [RiffRaff Diesel injector tear-down](https://www.riffraffdiesel.com/blog/73l-powerstroke-injector-tear-down-whats-inside/); [How HEUI Injectors Work](https://dieselhub.com/tech/heui.html)
- A minimum of about 500 psi oil pressure is needed for an injector to fire. One source says roughly 550 psi must act on the intensifier piston before it starts moving — [Motorcraft Diesel Engine Brochure / DieselHub (via search)](https://dieselhub.com/tech/heui.html)
- Enthusiast claim: oil pressure above about 3,200 psi gives minimal gains and is very hard on injectors (anecdotal) — [Drivingline](https://www.drivingline.com/articles/how-to-turn-up-the-wick-on-your-73l-power-stroke/)
- The HPOP supplies volume and the IPR controls pressure — [7.3 IPR replacement, DieselHub](https://www.dieselhub.com/repair/7.3-power-stroke-ipr-valve.html)
- A screen filter between the HPOP reservoir and the front cover stops large contaminants from reaching the HPOP and then the injectors. A screened HPOP gasket was added around late 2000 per one vendor, and another guide says late-1999-and-newer reservoirs have an integral screen in the lower gasket. Screened and unscreened gaskets are not interchangeable — [DieselHub HPOP reservoir guide](https://www.dieselhub.com/repair/7.3-power-stroke-hpop-reservoir.html); [Diesel World HPOP 101](https://www.dieselworldmag.com/?p=41176)
  - The two sources disagree on the screened gasket's timing (late 1999 vs about late 2000).
- A clogged micro-mesh screen can let the pilot valve stick open and dump pressure to the pan (one guide, DIY-level) — [7.3 HPOP Replacement guide](https://cartipsdaily.com/7-3-powerstroke-hpop-replacement)
- The Motorcraft brochure lists the 7.3L oil filter at 98.5% efficiency in coarse dust testing. It gives micron-based figures only for the 6.4L and 6.0L filters — [Motorcraft Diesel Engine Brochure](https://parts.ford.com/content/dam/ford-parts/resources/powertrainpdf/Motorcraft_Diesel_Engine_Brochure.pdf)
- One builder set injector armature clearance at about 0.003-0.004 in (roughly 76-102 microns). This is the solenoid armature gap, not the intensifier piston fit — [ford-trucks stock injector rebuild thread](https://www.ford-trucks.com/forums/1519773-stock-injector-rebuild.html) (anecdotal)
- A worn HPOP may struggle to reach 1,000 psi against a closed system (one source) — [cartipsdaily](https://cartipsdaily.com/7-3-powerstroke-hpop-replacement)

### Inferences
- The oil is the working fluid in a hydraulic servo with a poppet valve and a close-fitting intensifier piston. Anything that sticks or clogs those parts affects fueling directly.
- Since the 7.3L oil filter is rated by coarse-dust efficiency rather than microns, the screen's micron size and the piston-to-bore clearance are the limits that decide whether solid particles are a risk. Neither was found.

### Gaps
- No micron rating for the HPOP screen or screened gasket.
- No published diametral clearance for the intensifier piston, poppet or spool, or for the HPOP piston bores.
- The Ford service manual, Ford's HEUI training material and the injector-internal filter details were not obtained. Whether the 7.3 injectors have their own inlet screens was not confirmed.

## 2. MoS2 additive particle sizes and plausibility of risk to screens, HPOP, IPR and injectors

### Takeaway
Powder grades and dispersions range from tens of nanometers (well-dispersed) to a few microns, and particles can aggregate. No source gave a specific particle size for the common automotive MoS2 additives (e.g. Liqui Moly). Whether they could clog a screen of unknown mesh cannot be settled from what I found.

### Cited Findings
- A patent on MoS2 powders describes commercial grades with D50 below about 4 microns, with a dependent claim of D50 below about 2 microns — [US 8,808,661](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/8808661)
- A separate patent suggests metal sulfide particles of average size up to about 6 micrometers before dispersion and 50 nm or less after dispersion — [US 8,211,329](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/8211329)
- A tribology study found that the nanoparticles forming tribofilms originated from aggregates, not from well-dispersed nanoparticles in point contact. This means effective particle size in oil can exceed the nominal size — [Friction / Springer](https://link.springer.com/doi/10.1007/s40544-020-0426-8)
- A forum post in an engineering forum cited a product with an average particle size of about 0.3 microns. One reply said moly is no longer in general use as an engine oil additive because of "too many problems with clogged filters" (anecdotal, not 7.3-specific) — [Eng-Tips rotary engine thread](https://www.eng-tips.com/threads/use-of-mos2-in-a-rotary-engine.314558)
- A filter-delivery patent says PTFE particles under 2 microns pass through filter media. This is PTFE, so it is an analogy only — [US 6,045,692](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/6045692)
- A forum post says MoS2 is not oil soluble but can be dispersed as very fine particles. This is distinct from oil-soluble organo-molybdenum compounds used in finished oils — [BITOG MOS2 for HEUI thread](https://bobistheoilguy.com/forums/threads/mos2-for-heui-powerstroke.223859/) (anecdote)
- Vendor claim: Liqui Moly says its MoS2 Oil Additive is filter-compatible, tested with turbochargers and catalysts, and dosed at 3-5% of oil. It gives no particle size on the pages found — [Liqui Moly](https://www.liqui-moly.com/en/products/tips-and-topics/liqui-moly-oil-additive-the-classic-against-engine-wear.html) (marketing)

### Inferences
- If a product's particles are around 0.1-2 microns, they are smaller than typical screen mesh (often tens of microns) but could agglomerate. If the 7.3 screen is fine micro-mesh (one guide calls it micro-mesh), this is unverified.
- Risk is more plausible at tight-clearance spots (poppet, intensifier, IPR pilot) if particles agglomerate or settle. This is reasoning, not evidence.

### Gaps
- No particle size data for specific MoS2 products sold for engine oil. SDS/technical data sheets were not found.
- No lab or filter-plugging test of MoS2 in 7.3 HEUI oil.

## 3. What Ford, shops and forums say; documented failures and successes

### Takeaway
No documented failure or controlled success for MoS2 in the 7.3 HEUI was found. Evidence is forum anecdotes: some owners report easier cold starts and smoother running; others say "no additives in a 7.3." The 7.3 is reportedly among the engines least affected by HEUI stiction.

### Cited Findings
- Pro anecdotes: owners report Liqui Moly MoS2 helping cold starts (one started at -4 F with all injectors firing) and smoother injectors/engine — [BITOG](https://bobistheoilguy.com/forums/threads/mos2-for-heui-powerstroke.223859/); [ford-trucks molybdenum additive](https://www.ford-trucks.com/forums/445446-molybdenum-additive.html) (anecdotal)
- Con anecdotes: "oil additive = No" rule of thumb for the 7.3; a warning that some oils aerate with an additive, which matters because the injectors use oil pressure to fire — [ford-trucks additives thread](https://www.ford-trucks.com/forums/911456-additives-in-our-engine-oil-2.html) (anecdotal)
- A post says 7.3L engines are perhaps the least affected by HEUI stiction, which is mostly a 6.0L concern — [ford-trucks stiction thread](https://www.ford-trucks.com/forums/1404128-7-3-and-sticktion-issues.html) (anecdote)
- Stiction-fix products from vendors such as Hotshot's Secret are marketing claims, not independent tests — [Hotshot's Secret](https://www.hotshotsecret.com/bulletproof-your-oil)

### Inferences
- Absence of documented failures is weak evidence: no one collects such data, and failures would be hard to attribute.

### Gaps
- Individual forum threads were not read in full (fetch blocked). No diesel shop or rebuilder technical article specifically about MoS2 in the 7.3 was found.

## 4. Ford and oil-spec guidance on aftermarket additives

### Takeaway
Ford recommends only Ford/Motorcraft or equivalent products meeting its specs and says it does not believe aftermarket additives improve its systems. Additives alone do not automatically void the warranty. API oil guidance and industry sources caution that top-up additives can upset the balanced formulation.

### Cited Findings
- Ford: recommends only Ford/Motorcraft branded or equivalent products meeting the engineering specs, and does not believe aftermarket additives will improve system performance. Non-compliant maintenance, including additive use, does not automatically void the new-vehicle limited warranty — [Ford: What additives and flushes should I use](https://www.ford.com/support/how-tos/owner-resources/vehicle-maintenance/what-additives-and-flushes-should-i-use/)
- A 2017 dealer bulletin said Ford does not recommend CK-4/FA-4 oils for its diesels unless approved to WSS-M2C171-F1, which Ford says contains all CK-4 requirements plus more — [Motor bulletin 20180205](https://www.motor.com/wp-content/uploads/BULLETIN-20180205.pdf); [Automotive Fleet](https://www.automotive-fleet.com/news/ford-offers-ck-4-alternative-oil-for-super-duty-diesels). This concerns newer engines (3.2L/6.7L, phosphorus), not the 7.3L specifically.
- Industry: aftermarket packages can upset the balance of fully formulated oils; most engine makers do not recommend extra additives. Top-up additives are not subject to API/ACC code-of-practice requirements — [CCJ](https://www.ccjdigital.com/maintenance/oils-lubricants/article/14939616/oil-additives-blend-performance-and-protection); [FleetOwner](https://www.fleetowner.com/equipment/article/21693284/oil-additives-the-untold-story)

### Inferences
- The 7.3's original service oil specs (CI-4/CH-4 era) are not addressed in the sources found. Ford's general additive stance applies, but I did not locate 1994.5-2003 owner's manual text.

### Gaps
- No 7.3-era owner's manual wording on additives was found. No source addressed whether CK-4/CJ-4/CI-4 formulations specifically exclude or tolerate solid lubricant particles.

# Third-party notices

Kemon's own code is released under the MIT License (see LICENSE).
This file lists the third-party components bundled in the shipped
Android APK and desktop agent binaries, their copyright holders, and
the full texts of the licenses they are distributed under, as those
licenses require. A copy of this file (THIRD_PARTY_NOTICES.md) ships
inside the Linux tarball alongside LICENSE.

## Copyleft check

Every bundled component was inventoried (Android `releaseRuntimeClasspath`,
the fonts under `app/src/main/res/font/`, and the Rust dependency graph
locked in `agent/Cargo.lock` for both the Linux and Windows agent builds)
and its declared license checked. **No copyleft license incompatible with
MIT distribution is bundled**: no GPL, LGPL, AGPL, MPL, EPL, or similar
share-alike / copyleft component is present in the APK, the fonts, or
either agent binary. The most restrictive bundled terms are permissive
(MIT, Apache-2.0, BSD, ISC, Zlib, Unlicense, 0BSD), the SIL Open Font
License 1.1 for the fonts, Google's ML Kit / Google APIs Terms and the
Android SDK License for Google's closed components, and the Bouncy Castle
Licence for Bouncy Castle. Full texts are reproduced below.

## 1. Android app (APK)

Resolved from `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`.
Direct dependencies are declared in gradle/libs.versions.toml and
`app/build.gradle.kts`; everything else below is transitive and resolved
by Gradle to the single version shown. License names are taken from
each artifact's published POM (<licenses>), including parent-POM
inheritance where the artifact POM declares none.

### 1.1 Apache License 2.0 components

Copyright holders: The Android Open Source Project / Google LLC (AndroidX, Firebase,
Google DataTransport); JetBrains s.r.o. (Kotlin stdlib, kotlinx-coroutines, kotlinx-serialization,
org.jetbrains:annotations); the Apache Software Foundation contributors (ZXing);
Google LLC (Conscrypt, Guava ListenableFuture, AutoValue annotations); JSpecify contributors.

| Component (group:artifact) | Version |
| --- | --- |
| androidx.activity:activity-compose | 1.10.1 |
| androidx.activity:activity-ktx | 1.10.1 |
| androidx.activity:activity | 1.10.1 |
| androidx.annotation:annotation-experimental | 1.4.1 |
| androidx.annotation:annotation-jvm | 1.9.1 |
| androidx.annotation:annotation | 1.9.1 |
| androidx.appcompat:appcompat-resources | 1.6.1 |
| androidx.appcompat:appcompat | 1.6.1 |
| androidx.arch.core:core-common | 2.2.0 |
| androidx.arch.core:core-runtime | 2.2.0 |
| androidx.autofill:autofill | 1.0.0 |
| androidx.camera:camera-camera2 | 1.3.4 |
| androidx.camera:camera-lifecycle | 1.3.4 |
| androidx.camera:camera-video | 1.3.4 |
| androidx.camera:camera-view | 1.3.4 |
| androidx.collection:collection-jvm | 1.5.0 |
| androidx.collection:collection-ktx | 1.5.0 |
| androidx.collection:collection | 1.5.0 |
| androidx.compose.animation:animation-android | 1.8.1 |
| androidx.compose.animation:animation-core-android | 1.8.1 |
| androidx.compose.animation:animation-core | 1.8.1 |
| androidx.compose.animation:animation | 1.8.1 |
| androidx.compose.foundation:foundation-android | 1.8.1 |
| androidx.compose.foundation:foundation-layout-android | 1.8.1 |
| androidx.compose.foundation:foundation-layout | 1.8.1 |
| androidx.compose.foundation:foundation | 1.8.1 |
| androidx.compose.material:material-icons-core-android | 1.7.8 |
| androidx.compose.material:material-icons-core | 1.7.8 |
| androidx.compose.material:material-icons-extended-android | 1.7.8 |
| androidx.compose.material:material-icons-extended | 1.7.8 |
| androidx.compose.material:material-ripple-android | 1.8.1 |
| androidx.compose.material:material-ripple | 1.8.1 |
| androidx.compose.material3:material3-android | 1.4.0 |
| androidx.compose.material3:material3 | 1.4.0 |
| androidx.compose.runtime:runtime-android | 1.10.0 |
| androidx.compose.runtime:runtime-annotation-android | 1.10.0 |
| androidx.compose.runtime:runtime-annotation | 1.10.0 |
| androidx.compose.runtime:runtime-retain-android | 1.10.0 |
| androidx.compose.runtime:runtime-retain | 1.10.0 |
| androidx.compose.runtime:runtime-saveable-android | 1.10.0 |
| androidx.compose.runtime:runtime-saveable | 1.10.0 |
| androidx.compose.runtime:runtime | 1.10.0 |
| androidx.compose.ui:ui-android | 1.10.0 |
| androidx.compose.ui:ui-geometry-android | 1.10.0 |
| androidx.compose.ui:ui-geometry | 1.10.0 |
| androidx.compose.ui:ui-graphics-android | 1.10.0 |
| androidx.compose.ui:ui-graphics | 1.10.0 |
| androidx.compose.ui:ui-text-android | 1.10.0 |
| androidx.compose.ui:ui-text | 1.10.0 |
| androidx.compose.ui:ui-tooling-preview-android | 1.10.0 |
| androidx.compose.ui:ui-tooling-preview | 1.10.0 |
| androidx.compose.ui:ui-unit-android | 1.10.0 |
| androidx.compose.ui:ui-unit | 1.10.0 |
| androidx.compose.ui:ui-util-android | 1.10.0 |
| androidx.compose.ui:ui-util | 1.10.0 |
| androidx.compose.ui:ui | 1.10.0 |
| androidx.concurrent:concurrent-futures | 1.1.0 |
| androidx.core:core-ktx | 1.16.0 |
| androidx.core:core-viewtree | 1.0.0 |
| androidx.core:core | 1.16.0 |
| androidx.cursoradapter:cursoradapter | 1.0.0 |
| androidx.customview:customview-poolingcontainer | 1.0.0 |
| androidx.customview:customview | 1.0.0 |
| androidx.documentfile:documentfile | 1.0.0 |
| androidx.drawerlayout:drawerlayout | 1.0.0 |
| androidx.dynamicanimation:dynamicanimation | 1.0.0 |
| androidx.emoji2:emoji2-views-helper | 1.4.0 |
| androidx.emoji2:emoji2 | 1.4.0 |
| androidx.exifinterface:exifinterface | 1.3.2 |
| androidx.fragment:fragment | 1.3.6 |
| androidx.graphics:graphics-path | 1.0.1 |
| androidx.interpolator:interpolator | 1.0.0 |
| androidx.legacy:legacy-support-core-utils | 1.0.0 |
| androidx.lifecycle:lifecycle-common-java8 | 2.9.4 |
| androidx.lifecycle:lifecycle-common-jvm | 2.9.4 |
| androidx.lifecycle:lifecycle-common | 2.9.4 |
| androidx.lifecycle:lifecycle-livedata-core-ktx | 2.9.4 |
| androidx.lifecycle:lifecycle-livedata-core | 2.9.4 |
| androidx.lifecycle:lifecycle-livedata | 2.9.4 |
| androidx.lifecycle:lifecycle-process | 2.9.4 |
| androidx.lifecycle:lifecycle-runtime-android | 2.9.4 |
| androidx.lifecycle:lifecycle-runtime-compose-android | 2.9.4 |
| androidx.lifecycle:lifecycle-runtime-compose | 2.9.4 |
| androidx.lifecycle:lifecycle-runtime-ktx-android | 2.9.4 |
| androidx.lifecycle:lifecycle-runtime-ktx | 2.9.4 |
| androidx.lifecycle:lifecycle-runtime | 2.9.4 |
| androidx.lifecycle:lifecycle-viewmodel-android | 2.9.4 |
| androidx.lifecycle:lifecycle-viewmodel-compose-android | 2.9.4 |
| androidx.lifecycle:lifecycle-viewmodel-compose | 2.9.4 |
| androidx.lifecycle:lifecycle-viewmodel-ktx | 2.9.4 |
| androidx.lifecycle:lifecycle-viewmodel-savedstate-android | 2.9.4 |
| androidx.lifecycle:lifecycle-viewmodel-savedstate | 2.9.4 |
| androidx.lifecycle:lifecycle-viewmodel | 2.9.4 |
| androidx.loader:loader | 1.0.0 |
| androidx.localbroadcastmanager:localbroadcastmanager | 1.0.0 |
| androidx.print:print | 1.0.0 |
| androidx.profileinstaller:profileinstaller | 1.4.0 |
| androidx.resourceinspection:resourceinspection-annotation | 1.0.1 |
| androidx.savedstate:savedstate-android | 1.3.2 |
| androidx.savedstate:savedstate-compose-android | 1.3.2 |
| androidx.savedstate:savedstate-compose | 1.3.2 |
| androidx.savedstate:savedstate-ktx | 1.3.2 |
| androidx.savedstate:savedstate | 1.3.2 |
| androidx.startup:startup-runtime | 1.1.1 |
| androidx.tracing:tracing | 1.2.0 |
| androidx.transition:transition | 1.6.0 |
| androidx.vectordrawable:vectordrawable-animated | 1.1.0 |
| androidx.vectordrawable:vectordrawable | 1.1.0 |
| androidx.versionedparcelable:versionedparcelable | 1.1.1 |
| androidx.viewpager:viewpager | 1.0.0 |
| androidx.window:window-core-android | 1.5.0 |
| androidx.window:window-core | 1.5.0 |
| androidx.window:window | 1.5.0 |
| com.google.android.datatransport:transport-api | 2.2.1 |
| com.google.android.datatransport:transport-backend-cct | 2.3.3 |
| com.google.android.datatransport:transport-runtime | 2.2.6 |
| com.google.auto.value:auto-value-annotations | 1.6.3 |
| com.google.firebase:firebase-annotations | 16.0.0 |
| com.google.firebase:firebase-components | 16.1.0 |
| com.google.firebase:firebase-encoders-json | 17.1.0 |
| com.google.firebase:firebase-encoders | 16.1.0 |
| com.google.guava:listenablefuture | 1.0 |
| com.google.zxing:core | 3.5.3 |
| javax.inject:javax.inject | 1 |
| org.conscrypt:conscrypt-android | 2.5.3 |
| org.jetbrains:annotations | 23.0.0 |
| org.jetbrains.kotlin:kotlin-stdlib-common | 2.4.21 |
| org.jetbrains.kotlin:kotlin-stdlib | 2.4.21 |
| org.jetbrains.kotlinx:kotlinx-coroutines-android | 1.10.2 |
| org.jetbrains.kotlinx:kotlinx-coroutines-bom | 1.10.2 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm | 1.10.2 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core | 1.10.2 |
| org.jetbrains.kotlinx:kotlinx-serialization-bom | 1.7.3 |
| org.jetbrains.kotlinx:kotlinx-serialization-core-jvm | 1.7.3 |
| org.jetbrains.kotlinx:kotlinx-serialization-core | 1.7.3 |
| org.jspecify:jspecify | 1.0.0 |

Also:

| Component (group:artifact) | Version |
| --- | --- |
| androidx.camera:camera-core | 1.3.4 |

`androidx.camera:camera-core is Apache-2.0 and additionally bundles libyuv
(BSD 3-Clause, see section 1.5).

#### Apache License 2.0 -- full text

```

                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS

   APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "[]"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

   Copyright [yyyy] [name of copyright owner]

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
```
### 1.2 ML Kit (Google Terms)

Copyright Google LLC. ML Kit components are distributed under the ML Kit Terms of
Service, which incorporates the Google APIs Terms of Service. Both texts are the
canonical texts published by Google for these artifacts and are reproduced in full
below; the ML Kit terms additionally prohibit reverse engineering except as
permitted by applicable law and require informing app users about Google's
processing of ML Kit metrics data. The APK bundles only the on-device barcode
scanning APIs; input data is processed on-device.

| Component (group:artifact) | Version |
| --- | --- |
| com.google.android.gms:play-services-mlkit-barcode-scanning | 18.3.1 |
| com.google.mlkit:barcode-scanning-common | 17.0.0 |
| com.google.mlkit:common | 18.11.0 |
| com.google.mlkit:vision-common | 17.3.0 |
| com.google.mlkit:vision-interfaces | 16.3.0 |

#### ML Kit Terms of Service -- full text

```
# Terms &amp; Privacy

Last modified: May 14, 2025

## ML KIT Terms of Service

The following terms apply to your use of ML Kit APIs. These terms incorporate
and are subject to the Google [APIs Terms of Service](https://developers.google.com/terms.md.txt).

### General Terms

1. For purposes of these terms, machine learning models will be considered
   related software.

2. ML Kit APIs run on-device. When using the ML Kit APIs, you may not reverse
   engineer or attempt to extract the source code or any related software, except
   to the extent that this restriction is expressly prohibited by applicable law.

3. Your use of the ML Kit GenAI API is subject to the [ML Kit GenAI API
   Additional Terms of Service](https://developers.google.com/ml-kit/genai-terms).

## Privacy

When you use ML Kit APIs, processing of the input data (e.g. images, video,
text) fully happens on-device, and **ML Kit does not send that data and the
resultant outputs to Google servers**.

The ML Kit APIs may contact Google servers from time to time in order to receive
things like bug fixes, updated models and hardware accelerator compatibility
information. The ML Kit APIs also send metrics about the performance and
utilization of the APIs in your app to Google. Google uses this metrics data to
measure performance, debug, maintain and improve the APIs, and detect misuse or
abuse, as further described in our [Privacy Policy](https://policies.google.com/privacy).

**You are responsible for informing users of your app about Google's processing
of ML Kit metrics data as required by applicable law.**

For additional details to help support your Google Play and Apple App Store
disclosures requirements, please refer to:

- [Google Play's data disclosure requirements](https://developers.google.com/ml-kit/android-data-disclosure.md.txt)
- [Apple's App Store data disclosure requirements](https://developers.google.com/ml-kit/ios-data-disclosure.md.txt)
```
#### Google APIs Terms of Service (incorporated by the ML Kit Terms) -- full text

```
# Google APIs Terms of Service

Last modified: November 9, 2021 [(see previous version)](https://developers.google.com/terms/2020.md.txt)

Thank you for using Google's APIs, other developer services, and associated
software (collectively, "APIs"). By accessing or using our APIs, you are
agreeing to the terms below. If there is a conflict between these terms and
additional terms applicable to a given API, the additional terms will control
for that conflict. Collectively, we refer to the terms below, any additional
terms, terms within the accompanying API documentation, and any applicable
policies and guidelines as the "Terms." You agree to comply with the Terms and
that the Terms control your relationship with us. So please read all the Terms
carefully. If you use the APIs as an interface to, or in conjunction with other
Google products or services, then the terms for those other products or services
also apply.

Under the Terms, "Google" means Google LLC, with offices at 1600 Amphitheatre
Parkway, Mountain View, California 94043, United States, unless set forth
otherwise in additional terms applicable for a given API. We may refer to
"Google" as "we", "our", or "us" in the Terms.

## Section 1: Account and Registration

### a. Accepting the Terms

You may not use the APIs and may not accept the Terms if (a) you are not of
legal age to form a binding contract with Google, or (b) you are a person barred
from using or receiving the APIs under the applicable laws of the United States
or other countries including the country in which you are resident or from which
you use the APIs.

### b. Entity Level Acceptance

If you are using the APIs on behalf of an entity, you represent and warrant that
you have authority to bind that entity to the Terms and by accepting the Terms,
you are doing so on behalf of that entity (and all references to "you" in the
Terms refer to that entity).

### c. Registration

In order to access certain APIs you may be required to provide certain
information (such as identification or contact details) as part of the
registration process for the APIs, or as part of your continued use of the APIs.
Any registration information you give to Google will always be accurate and up
to date and you'll inform us promptly of any updates.

### d. Subsidiaries and Affiliates

Google has subsidiaries and affiliated legal entities around the world. These
companies may provide the APIs to you on behalf of Google and the Terms will
also govern your relationship with these companies.

## Section 2: Using Our APIs

### a. Your End Users

You will require your end users to comply with (and not knowingly enable them to
violate) applicable law, regulation, and the Terms.

### b. Compliance with Law, Third Party Rights, and Other Google Terms of Service

You will comply with all applicable law, regulation, and third party rights
(including without limitation laws regarding the import or export of data or
software, privacy, and local laws). You will not use the APIs to encourage or
promote illegal activity or violation of third party rights. You will not
violate any other terms of service with Google (or its affiliates).

### c. Permitted Access

You will only access (or attempt to access) an API by the means described in the
documentation of that API. If Google assigns you developer credentials (e.g.
client IDs), you must use them with the applicable APIs. You will not
misrepresent or mask either your identity or your API Client's identity when
using the APIs or developer accounts.

### d. API Limitations

Google sets and enforces limits on your use of the APIs (e.g. limiting the
number of API requests that you may make or the number of users you may serve),
in our sole discretion. You agree to, and will not attempt to circumvent, such
limitations documented with each API. If you would like to use any API beyond
these limits, you must obtain Google's express consent (and Google may decline
such request or condition acceptance on your agreement to additional terms
and/or charges for that use). To seek such approval, contact the relevant Google
API team for information (e.g. by using the Google developers console).

### e. Open Source Software

Some of the software required by or included in our APIs may be offered under an
open source license. Open source software licenses constitute separate written
agreements. For certain APIs, open source software is listed in the
documentation. To the limited extent the open source software license expressly
supersedes the Terms, the open source license instead sets forth your agreement
with Google for the applicable open source software.

### f. Communication with Google

We may send you certain communications in connection with your use of the APIs.
Please review the applicable API documentation for information about opting out
of certain types of communication.

### g. Feedback

If you provide feedback or suggestions about our APIs, then we (and those we
allow) may use such information without obligation to you.

### h. Non-Exclusivity

The Terms are non-exclusive. You acknowledge that Google may develop products or
services that may compete with the API Clients or any other products or
services.

### i. Google Controller-Controller Data Protection Terms

To the extent required by data protection laws applicable to the parties'
processing of personal data under these Terms, the parties agree to the
[Google Controller-Controller Data Protection Terms](https://privacy.google.com/businesses/gdprcontrollerterms).

## Section 3: Your API Clients

### a. API Clients and Monitoring

The APIs are designed to help you enhance your websites and applications ("API
Client(s)"). YOU AGREE THAT GOOGLE MAY MONITOR USE OF THE APIS TO ENSURE
QUALITY, IMPROVE GOOGLE PRODUCTS AND SERVICES, AND VERIFY YOUR COMPLIANCE WITH
THE TERMS. This monitoring may include Google accessing and using your API
Client, for example to identify security issues that could affect Google or its
users. You will not interfere with this monitoring. Google may use any technical
means to overcome such interference. Google may suspend access to the APIs by
you or your API Client without notice if we reasonably believe that you are in
violation of the Terms.

### b. Security

You will use commercially reasonable efforts to protect user information
collected by your API Client, including personal data, from unauthorized access or use and will promptly report to your users
any unauthorized access or use of such information to the extent required by
applicable law.

### c. Ownership

Google does not acquire ownership in your API Clients, and by using our APIs,
you do not acquire ownership of any rights in our APIs or the content that is
accessed through our APIs.

### d. User Privacy and API Clients

You will comply with (1) all applicable privacy laws and regulations including
those applying to personal data and (2) the
[Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy.md.txt),
which governs your use of the APIs when you request access to Google user
information. You will provide and adhere to a privacy policy for your API Client
that clearly and accurately describes to users of your API Client what user
information you collect and how you use and share such information (including
for advertising) with Google and third parties.

## Section 4: Prohibitions and Confidentiality

### a. API Prohibitions

When using the APIs, you may not (or allow those acting on your behalf to):

1. Sublicense an API for use by a third party. Consequently, you will not create an API Client that functions substantially the same as the APIs and offer it for use by third parties.
2. Perform an action with the intent of introducing to Google products and services any viruses, worms, defects, Trojan horses, malware, or any items of a destructive nature.
3. Defame, abuse, harass, stalk, or threaten others.
4. Interfere with or disrupt the APIs or the servers or networks providing the APIs.
5. Promote or facilitate unlawful online gambling or disruptive commercial messages or advertisements.
6. Reverse engineer or attempt to extract the source code from any API or any related software, except to the extent that this restriction is expressly prohibited by applicable law.
7. Use the APIs for any activities where the use or failure of the APIs could lead to death, personal injury, or environmental damage (such as the operation of nuclear facilities, air traffic control, or life support systems).
8. Use the APIs to process or store any data that is subject to the International Traffic in Arms Regulations maintained by the U.S. Department of State.
9. Remove, obscure, or alter any Google terms of service or any links to or notices of those terms.

Unless otherwise specified in writing by Google, Google does not intend use of
the APIs to create obligations under the Health Insurance Portability and
Accountability Act, as amended ("HIPAA"), and makes no representations that the
APIs satisfy HIPAA requirements. If you are (or become) a "covered entity" or
"business associate" as defined in HIPAA, you will not use the APIs for any
purpose or in any manner involving transmitting protected health information to
Google unless you have received prior written consent to such use from Google.

### b. Confidential Matters

1. Developer credentials (such as passwords, keys, and client IDs) are intended to be used by you and identify your API Client. You will keep your credentials confidential and make reasonable efforts to prevent and discourage other API Clients from using your credentials. Developer credentials may not be embedded in open source projects.
2. Our communications to you and our APIs may contain Google confidential information. Google confidential information includes any materials, communications, and information that are marked confidential or that would normally be considered confidential under the circumstances. If you receive any such information, then you will not disclose it to any third party without Google's prior written consent. Google confidential information does not include information that you independently developed, that was rightfully given to you by a third party without confidentiality obligation, or that becomes public through no fault of your own. You may disclose Google confidential information when compelled to do so by law if you provide us reasonable prior notice, unless a court orders that we not receive notice.

## Section 5: Content

### a. Content Accessible Through our APIs

Our APIs contain some third party content (such as text, images, videos, audio,
or software). This content is the sole responsibility of the person that makes
it available. We may sometimes review content to determine whether it is illegal
or violates our policies or the Terms, and we may remove or refuse to display
content. Finally, content accessible through our APIs may be subject to
intellectual property rights, and, if so, you may not use it unless you are
licensed to do so by the owner of that content or are otherwise permitted by
law. Your access to the content provided by the API may be restricted, limited,
or filtered in accordance with applicable law, regulation, and policy.

### b. Submission of Content

Some of our APIs allow the submission of content. Google does not acquire any
ownership of any intellectual property rights in the content that you submit to
our APIs through your API Client, except as expressly provided in the Terms. For
the sole purpose of enabling Google to provide, secure, and improve the APIs
(and the related service(s)) and only in accordance with the applicable Google
privacy policies, you give Google a perpetual, irrevocable, worldwide,
sublicensable, royalty-free, and non-exclusive license to Use content submitted,
posted, or displayed to or from the APIs through your API Client. "Use" means
use, host, store, modify, communicate, and publish. Before you submit content to
our APIs through your API Client, you will ensure that you have the necessary
rights (including the necessary rights from your end users) to grant us the
license.

### c. Retrieval of content

When a user's non-public content is obtained through the APIs, you may not
expose that content to other users or to third parties without explicit opt-in
consent from that user.

### d. Data Portability

Google supports data portability. For as long as you use or store any user data
that you obtained through the APIs, you agree to enable your users to export
their equivalent data to other services or applications of their choice in a way
that's substantially as fast and easy as exporting such data from Google
products and services, subject to applicable laws, and you agree that you will
not make that data available to third parties who do not also abide by this
obligation.

### e. Prohibitions on Content

Unless expressly permitted by the content owner or by applicable law, you will
not, and will not permit your end users or others acting on your behalf to, do
the following with content returned from the APIs:

1. Scrape, build databases, or otherwise create permanent copies of such content, or keep cached copies longer than permitted by the cache header;
2. Copy, translate, modify, create a derivative work of, sell, lease, lend, convey, distribute, publicly display, or sublicense to any third party;
3. Misrepresent the source or ownership; or
4. Remove, obscure, or alter any copyright, trademark, or other proprietary rights notices; or falsify or delete any author attributions, legal notices, or other labels of the origin or source of material.

## Section 6: Brand Features; Attribution

### a. Brand Features

"Brand Features" is defined as the trade names, trademarks, service marks,
logos, domain names, and other distinctive brand features of each party. Except
where expressly stated, the Terms do not grant either party any right, title, or
interest in or to the other party's Brand Features. All use by you of Google's
Brand Features (including any goodwill associated therewith) will inure to the
benefit of Google.

### b. Attribution

You agree to display any attribution(s) required by Google as described in the
documentation for the API. Google hereby grants to you a nontransferable,
nonsublicenseable, nonexclusive license while the Terms are in effect to display
Google's Brand Features for the purpose of promoting or advertising that you use
the APIs. You must only use the Google Brand Features in accordance with the
Terms and for the purpose of fulfilling your obligations under this Section. In
using Google's Brand Features, you must follow the [Google Brand Features Use
Guidelines](https://www.google.com/permissions/guidelines.html). You understand
and agree that Google has the sole discretion to determine whether your
attribution(s) and use of Google's Brand Features are in accordance with the
above requirements and guidelines.

### c. Publicity

You will not make any statement regarding your use of an API which suggests
partnership with, sponsorship by, or endorsement by Google without Google's
prior written approval.

### d. Promotional and Marketing Use

In the course of promoting, marketing, or demonstrating the APIs you are using
and the associated Google products, Google may produce and distribute incidental
depictions, including screenshots, video, or other content from your API Client,
and may use your company or product name. You grant us all necessary rights for
the above purposes.

## Section 7: Privacy and Copyright Protection

### a. Google Privacy Policies

By using our APIs, Google may use submitted information in accordance with our
[privacy policies](https://www.google.com/policies/privacy/).

### b. Google DMCA Policy

We provide information to help copyright holders manage their intellectual
property online, but we can't determine whether something is being used legally
or not without their input. We respond to notices of alleged copyright
infringement and terminate accounts of repeat infringers according to the
process set out in the U.S. Digital Millennium Copyright Act. If you think
somebody is violating your copyrights and want to notify us, you can find
information about submitting notices and Google's policy about responding to
notices in our [Help Center](https://www.google.com/dmca.html).

## Section 8: Termination

### a. Termination

You may stop using our APIs at any time with or without notice. Further, if you
want to terminate the Terms, you must provide Google with prior written notice
and upon termination, cease your use of the applicable APIs. Google reserves the
right to terminate the Terms with you or discontinue the APIs or any portion or
feature or your access thereto for any reason and at any time without liability
or other obligation to you.

### b. Your Obligations Post-Termination

Upon any termination of the Terms or discontinuation of your access to an API,
you will immediately stop using the API, cease all use of the Google Brand
Features, and delete any cached or stored content that was permitted by the
cache header under Section 5. Google may independently communicate with any
account owner whose account(s) are associated with your API Client and developer
credentials to provide notice of the termination of your right to use an API.

### c. Surviving Provisions

When the Terms come to an end, those terms that by their nature are intended to
continue indefinitely will continue to apply, including but not limited to:
Sections 4b, 5, 8, 9, and 10.

## Section 9: Liability for our APIs

### a. WARRANTIES

EXCEPT AS EXPRESSLY SET OUT IN THE TERMS, NEITHER GOOGLE NOR ITS SUPPLIERS OR
DISTRIBUTORS MAKE ANY SPECIFIC PROMISES ABOUT THE APIS. FOR EXAMPLE, WE DON'T
MAKE ANY COMMITMENTS ABOUT THE CONTENT ACCESSED THROUGH THE APIS, THE SPECIFIC
FUNCTIONS OF THE APIS, OR THEIR RELIABILITY, AVAILABILITY, OR ABILITY TO MEET
YOUR NEEDS. WE PROVIDE THE APIS "AS IS".

SOME JURISDICTIONS PROVIDE FOR CERTAIN WARRANTIES, LIKE THE IMPLIED WARRANTY
OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE, AND NON-INFRINGEMENT.
EXCEPT AS EXPRESSLY PROVIDED FOR IN THE TERMS, TO THE EXTENT PERMITTED BY LAW,
WE EXCLUDE ALL WARRANTIES, GUARANTEES, CONDITIONS, REPRESENTATIONS, AND
UNDERTAKINGS.

### b. LIMITATION OF LIABILITY

WHEN PERMITTED BY LAW, GOOGLE, AND GOOGLE'S SUPPLIERS AND DISTRIBUTORS, WILL
NOT BE RESPONSIBLE FOR LOST PROFITS, REVENUES, OR DATA; FINANCIAL LOSSES; OR
INDIRECT, SPECIAL, CONSEQUENTIAL, EXEMPLARY, OR PUNITIVE DAMAGES.

TO THE EXTENT PERMITTED BY LAW, THE TOTAL LIABILITY OF GOOGLE, AND ITS
SUPPLIERS AND DISTRIBUTORS, FOR ANY CLAIM UNDER THE TERMS, INCLUDING FOR ANY
IMPLIED WARRANTIES, IS LIMITED TO THE AMOUNT YOU PAID US TO USE THE APPLICABLE
APIS (OR, IF WE CHOOSE, TO SUPPLYING YOU THE APIS AGAIN) DURING THE SIX MONTHS
PRIOR TO THE EVENT GIVING RISE TO THE LIABILITY.

IN ALL CASES, GOOGLE, AND ITS SUPPLIERS AND DISTRIBUTORS, WILL NOT BE LIABLE
FOR ANY EXPENSE, LOSS, OR DAMAGE THAT IS NOT REASONABLY FORESEEABLE.

### c. Indemnification

Unless prohibited by applicable law, if you are a business, you will defend and
indemnify Google, and its affiliates, directors, officers, employees, and users,
against all liabilities, damages, losses, costs, fees (including legal fees),
and expenses relating to any allegation or third-party legal proceeding to the
extent arising from:

1. your misuse or your end user's misuse of the APIs;
2. your violation or your end user's violation of the Terms; or
3. any content or data routed into or used with the APIs by you, those acting on your behalf, or your end users.

## Section 10: General Provisions

### a. Modification

We may modify the Terms or any portion to, for example, reflect changes to the
law or changes to our APIs. You should look at the Terms regularly. We'll post
notice of modifications to the Terms within the documentation of each applicable
API, to this website, and/or in the Google developers console. Changes will not
apply retroactively and will become effective no sooner than 30 days after they
are posted. But changes addressing new functions for an API or changes made for
legal reasons will be effective immediately. If you do not agree to the modified
Terms for an API, you should discontinue your use of that API. Your continued
use of the API constitutes your acceptance of the modified Terms.

### b. U.S. Federal Agency Entities

The APIs were developed solely at private expense and are commercial computer
software and related documentation within the meaning of the applicable U.S.
Federal Acquisition Regulation and agency supplements thereto.

### c. General Legal Terms

We each agree to contract in the English language. If we provide a translation
of the Terms, we do so for your convenience only and the English Terms will
solely govern our relationship. The Terms do not create any third party
beneficiary rights or any agency, partnership, or joint venture. Nothing in the
Terms will limit either party's ability to seek injunctive relief. We are not
liable for failure or delay in performance to the extent caused by circumstances
beyond our reasonable control. If you do not comply with the Terms, and Google
does not take action right away, this does not mean that Google is giving up any
rights that it may have (such as taking action in the future). If it turns out
that a particular term is not enforceable, this will not affect any other terms.
The Terms are the entire agreement between you and Google relating to its
subject and supersede any prior or contemporaneous agreements on that subject.
For information about how to contact Google, please visit our [contact
page](https://www.google.com/intl/en/contact/).

Except as set forth below: (i) the laws of California, U.S.A., excluding
California's conflict of laws rules, will apply to any disputes arising out of
or related to the Terms or the APIs and (ii) ALL CLAIMS ARISING OUT OF OR
RELATING TO THE TERMS OR THE APIS WILL BE LITIGATED EXCLUSIVELY IN THE FEDERAL
OR STATE COURTS OF SANTA CLARA COUNTY, CALIFORNIA, USA, AND YOU AND GOOGLE
CONSENT TO PERSONAL JURISDICTION IN THOSE COURTS.

If you are accepting the Terms on behalf of a United States federal government
entity, then the following applies instead of the paragraph above: the laws of
the United States of America, excluding its conflict of laws rules, will apply
to any disputes arising out of or related to the Terms or the APIs. Solely to
the extent permitted by United States Federal law: (i) the laws of the State of
California (excluding California's conflict of laws rules) will apply in the
absence of applicable federal law; and (ii) FOR ALL CLAIMS ARISING OUT OF OR
RELATING TO THE TERMS OR THE APIS, THE PARTIES CONSENT TO PERSONAL JURISDICTION
IN, AND THE EXCLUSIVE VENUE OF, THE COURTS IN SANTA CLARA COUNTY, CALIFORNIA.

If you are accepting the Terms on behalf of a United States city, county, or
state government entity, then the following applies instead of the paragraph
above: the parties agree to remain silent regarding governing law and venue.
```
### 1.3 Android SDK License (Google Play services support libraries)

Copyright Google LLC. These support libraries are distributed under the Android
Software Development Kit License Agreement. Its canonical text is reproduced in
full below.

| Component (group:artifact) | Version |
| --- | --- |
| com.google.android.gms:play-services-base | 18.5.0 |
| com.google.android.gms:play-services-basement | 18.4.0 |
| com.google.android.gms:play-services-tasks | 18.2.0 |
| com.google.android.odml:image | 1.0.0-beta1 |

#### Android Software Development Kit License Agreement -- full text

```
# Terms and conditions

This is the Android Software Development Kit License Agreement

### 1. Introduction

1.1 The Android Software Development Kit (referred to in the License Agreement as the "SDK" and specifically including the Android system files, packaged APIs, and Google APIs add-ons) is licensed to you subject to the terms of the License Agreement. The License Agreement forms a legally binding contract between you and Google in relation to your use of the SDK. 1.2 "Android" means the Android software stack for devices, as made available under the Android Open Source Project, which is located at the following URL: https://source.android.com/, as updated from time to time. 1.3 A "compatible implementation" means any Android device that (i) complies with the Android Compatibility Definition document, which can be found at the Android compatibility website (https://source.android.com/compatibility) and which may be updated from time to time; and (ii) successfully passes the Android Compatibility Test Suite (CTS). 1.4 "Google" means Google LLC, organized under the laws of the State of Delaware, USA, and operating under the laws of the USA with principal place of business at 1600 Amphitheatre Parkway, Mountain View, CA 94043, USA.

### 2. Accepting this License Agreement

2.1 In order to use the SDK, you must first agree to the License Agreement. You may not use the SDK if you do not accept the License Agreement. 2.2 By clicking to accept and/or using this SDK, you hereby agree to the terms of the License Agreement. 2.3 You may not use the SDK and may not accept the License Agreement if you are a person barred from receiving the SDK under the laws of the United States or other countries, including the country in which you are resident or from which you use the SDK. 2.4 If you are agreeing to be bound by the License Agreement on behalf of your employer or other entity, you represent and warrant that you have full legal authority to bind your employer or such entity to the License Agreement. If you do not have the requisite authority, you may not accept the License Agreement or use the SDK on behalf of your employer or other entity.

### 3. SDK License from Google

3.1 Subject to the terms of the License Agreement, Google grants you a limited, worldwide, royalty-free, non-assignable, non-exclusive, and non-sublicensable license to use the SDK solely to develop applications for compatible implementations of Android. 3.2 You may not use this SDK to develop applications for other platforms (including non-compatible implementations of Android) or to develop another SDK. You are of course free to develop applications for other platforms, including non-compatible implementations of Android, provided that this SDK is not used for that purpose. 3.3 You agree that Google or third parties own all legal right, title and interest in and to the SDK, including any Intellectual Property Rights that subsist in the SDK. "Intellectual Property Rights" means any and all rights under patent law, copyright law, trade secret law, trademark law, and any and all other proprietary rights. Google reserves all rights not expressly granted to you. 3.4 You may not use the SDK for any purpose not expressly permitted by the License Agreement. Except to the extent required by applicable third party licenses, you may not copy (except for backup purposes), modify, adapt, redistribute, decompile, reverse engineer, disassemble, or create derivative works of the SDK or any part of the SDK. 3.5 Use, reproduction and distribution of components of the SDK licensed under an open source software license are governed solely by the terms of that open source software license and not the License Agreement. 3.6 You agree that the form and nature of the SDK that Google provides may change without prior notice to you and that future versions of the SDK may be incompatible with applications developed on previous versions of the SDK. You agree that Google may stop (permanently or temporarily) providing the SDK (or any features within the SDK) to you or to users generally at Google's sole discretion, without prior notice to you. 3.7 Nothing in the License Agreement gives you a right to use any of Google's trade names, trademarks, service marks, logos, domain names, or other distinctive brand features. 3.8 You agree that you will not remove, obscure, or alter any proprietary rights notices (including copyright and trademark notices) that may be affixed to or contained within the SDK.

### 4. Use of the SDK by You

4.1 Google agrees that it obtains no right, title or interest from you (or your licensors) under the License Agreement in or to any software applications that you develop using the SDK, including any intellectual property rights that subsist in those applications. 4.2 You agree to use the SDK and write applications only for purposes that are permitted by (a) the License Agreement and (b) any applicable law, regulation or generally accepted practices or guidelines in the relevant jurisdictions (including any laws regarding the export of data or software to and from the United States or other relevant countries). 4.3 You agree that if you use the SDK to develop applications for general public users, you will protect the privacy and legal rights of those users. If the users provide you with user names, passwords, or other login information or personal information, you must make the users aware that the information will be available to your application, and you must provide legally adequate privacy notice and protection for those users. If your application stores personal or sensitive information provided by users, it must do so securely. If the user provides your application with Google Account information, your application may only use that information to access the user's Google Account when, and for the limited purposes for which, the user has given you permission to do so. 4.4 You agree that you will not engage in any activity with the SDK, including the development or distribution of an application, that interferes with, disrupts, damages, or accesses in an unauthorized manner the servers, networks, or other properties or services of any third party including, but not limited to, Google or any mobile communications carrier. 4.5 You agree that you are solely responsible for (and that Google has no responsibility to you or to any third party for) any data, content, or resources that you create, transmit or display through Android and/or applications for Android, and for the consequences of your actions (including any loss or damage which Google may suffer) by doing so. 4.6 You agree that you are solely responsible for (and that Google has no responsibility to you or to any third party for) any breach of your obligations under the License Agreement, any applicable third party contract or Terms of Service, or any applicable law or regulation, and for the consequences (including any loss or damage which Google or any third party may suffer) of any such breach.

### 5. Your Developer Credentials

5.1 You agree that you are responsible for maintaining the confidentiality of any developer credentials that may be issued to you by Google or which you may choose yourself and that you will be solely responsible for all applications that are developed under your developer credentials.

### 6. Privacy and Information

6.1 In order to continually innovate and improve the SDK, Google may collect certain usage statistics from the software including but not limited to a unique identifier, associated IP address, version number of the software, and information on which tools and/or services in the SDK are being used and how they are being used. Before any of this information is collected, the SDK will notify you and seek your consent. If you withhold consent, the information will not be collected. 6.2 The data collected is examined in the aggregate to improve the SDK and is maintained in accordance with Google's Privacy Policy, which is located at the following URL: https://policies.google.com/privacy 6.3 Anonymized and aggregated sets of the data may be shared with Google partners to improve the SDK.

### 7. Third Party Applications

7.1 If you use the SDK to run applications developed by a third party or that access data, content or resources provided by a third party, you agree that Google is not responsible for those applications, data, content, or resources. You understand that all data, content or resources which you may access through such third party applications are the sole responsibility of the person from which they originated and that Google is not liable for any loss or damage that you may experience as a result of the use or access of any of those third party applications, data, content, or resources. 7.2 You should be aware the data, content, and resources presented to you through such a third party application may be protected by intellectual property rights which are owned by the providers (or by other persons or companies on their behalf). You may not modify, rent, lease, loan, sell, distribute or create derivative works based on these data, content, or resources (either in whole or in part) unless you have been specifically given permission to do so by the relevant owners. 7.3 You acknowledge that your use of such third party applications, data, content, or resources may be subject to separate terms between you and the relevant third party. In that case, the License Agreement does not affect your legal relationship with these third parties.

### 8. Using Android APIs

8.1 Google Data APIs 8.1.1 If you use any API to retrieve data from Google, you acknowledge that the data may be protected by intellectual property rights which are owned by Google or those parties that provide the data (or by other persons or companies on their behalf). Your use of any such API may be subject to additional Terms of Service. You may not modify, rent, lease, loan, sell, distribute or create derivative works based on this data (either in whole or in part) unless allowed by the relevant Terms of Service. 8.1.2 If you use any API to retrieve a user's data from Google, you acknowledge and agree that you shall retrieve data only with the user's explicit consent and only when, and for the limited purposes for which, the user has given you permission to do so. If you use the Android Recognition Service API, documented at the following URL:<https://developer.android.com/reference/android/speech/RecognitionService>, as updated from time to time, you acknowledge that the use of the API is subject to the Data Processing Addendum for Products where Google is a Data Processor, which is located at the following URL:<https://privacy.google.com/businesses/gdprprocessorterms/>, as updated from time to time. By clicking to accept, you hereby agree to the terms of the Data Processing Addendum for Products where Google is a Data Processor.

### 9. Terminating this License Agreement

9.1 The License Agreement will continue to apply until terminated by either you or Google as set out below. 9.2 If you want to terminate the License Agreement, you may do so by ceasing your use of the SDK and any relevant developer credentials. 9.3 Google may at any time, terminate the License Agreement with you if: (A) you have breached any provision of the License Agreement; or (B) Google is required to do so by law; or (C) the partner with whom Google offered certain parts of SDK (such as APIs) to you has terminated its relationship with Google or ceased to offer certain parts of the SDK to you; or (D) Google decides to no longer provide the SDK or certain parts of the SDK to users in the country in which you are resident or from which you use the service, or the provision of the SDK or certain SDK services to you by Google is, in Google's sole discretion, no longer commercially viable. 9.4 When the License Agreement comes to an end, all of the legal rights, obligations and liabilities that you and Google have benefited from, been subject to (or which have accrued over time whilst the License Agreement has been in force) or which are expressed to continue indefinitely, shall be unaffected by this cessation, and the provisions of paragraph 14.7 shall continue to apply to such rights, obligations and liabilities indefinitely.

### 10. DISCLAIMER OF WARRANTIES

10.1 YOU EXPRESSLY UNDERSTAND AND AGREE THAT YOUR USE OF THE SDK IS AT YOUR SOLE RISK AND THAT THE SDK IS PROVIDED "AS IS" AND "AS AVAILABLE" WITHOUT WARRANTY OF ANY KIND FROM GOOGLE. 10.2 YOUR USE OF THE SDK AND ANY MATERIAL DOWNLOADED OR OTHERWISE OBTAINED THROUGH THE USE OF THE SDK IS AT YOUR OWN DISCRETION AND RISK AND YOU ARE SOLELY RESPONSIBLE FOR ANY DAMAGE TO YOUR COMPUTER SYSTEM OR OTHER DEVICE OR LOSS OF DATA THAT RESULTS FROM SUCH USE. 10.3 GOOGLE FURTHER EXPRESSLY DISCLAIMS ALL WARRANTIES AND CONDITIONS OF ANY KIND, WHETHER EXPRESS OR IMPLIED, INCLUDING, BUT NOT LIMITED TO THE IMPLIED WARRANTIES AND CONDITIONS OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NON-INFRINGEMENT.

### 11. LIMITATION OF LIABILITY

11.1 YOU EXPRESSLY UNDERSTAND AND AGREE THAT GOOGLE, ITS SUBSIDIARIES AND AFFILIATES, AND ITS LICENSORS SHALL NOT BE LIABLE TO YOU UNDER ANY THEORY OF LIABILITY FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, CONSEQUENTIAL OR EXEMPLARY DAMAGES THAT MAY BE INCURRED BY YOU, INCLUDING ANY LOSS OF DATA, WHETHER OR NOT GOOGLE OR ITS REPRESENTATIVES HAVE BEEN ADVISED OF OR SHOULD HAVE BEEN AWARE OF THE POSSIBILITY OF ANY SUCH LOSSES ARISING.

### 12. Indemnification

12.1 To the maximum extent permitted by law, you agree to defend, indemnify and hold harmless Google, its affiliates and their respective directors, officers, employees and agents from and against any and all claims, actions, suits or proceedings, as well as any and all losses, liabilities, damages, costs and expenses (including reasonable attorneys fees) arising out of or accruing from (a) your use of the SDK, (b) any application you develop on the SDK that infringes any copyright, trademark, trade secret, trade dress, patent or other intellectual property right of any person or defames any person or violates their rights of publicity or privacy, and (c) any non-compliance by you with the License Agreement.

### 13. Changes to the License Agreement

13.1 Google may make changes to the License Agreement as it distributes new versions of the SDK. When these changes are made, Google will make a new version of the License Agreement available on the website where the SDK is made available.

### 14. General Legal Terms

14.1 The License Agreement constitutes the whole legal agreement between you and Google and governs your use of the SDK (excluding any services which Google may provide to you under a separate written agreement), and completely replaces any prior agreements between you and Google in relation to the SDK. 14.2 You agree that if Google does not exercise or enforce any legal right or remedy which is contained in the License Agreement (or which Google has the benefit of under any applicable law), this will not be taken to be a formal waiver of Google's rights and that those rights or remedies will still be available to Google. 14.3 If any court of law, having the jurisdiction to decide on this matter, rules that any provision of the License Agreement is invalid, then that provision will be removed from the License Agreement without affecting the rest of the License Agreement. The remaining provisions of the License Agreement will continue to be valid and enforceable. 14.4 You acknowledge and agree that each member of the group of companies of which Google is the parent shall be third party beneficiaries to the License Agreement and that such other companies shall be entitled to directly enforce, and rely upon, any provision of the License Agreement that confers a benefit on (or rights in favor of) them. Other than this, no other person or company shall be third party beneficiaries to the License Agreement. 14.5 EXPORT RESTRICTIONS. THE SDK IS SUBJECT TO UNITED STATES EXPORT LAWS AND REGULATIONS. YOU MUST COMPLY WITH ALL DOMESTIC AND INTERNATIONAL EXPORT LAWS AND REGULATIONS THAT APPLY TO THE SDK. THESE LAWS INCLUDE RESTRICTIONS ON DESTINATIONS, END USERS AND END USE. 14.6 The rights granted in the License Agreement may not be assigned or transferred by either you or Google without the prior written approval of the other party. Neither you nor Google shall be permitted to delegate their responsibilities or obligations under the License Agreement without the prior written approval of the other party. 14.7 The License Agreement, and your relationship with Google under the License Agreement, shall be governed by the laws of the State of California without regard to its conflict of laws provisions. You and Google agree to submit to the exclusive jurisdiction of the courts located within the county of Santa Clara, California to resolve any legal matter arising from the License Agreement. Notwithstanding this, you agree that Google shall still be allowed to apply for injunctive remedies (or an equivalent type of urgent legal relief) in any jurisdiction.*July 27, 2021*
```
### 1.4 Bouncy Castle

Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc. Distributed under the
Bouncy Castle Licence (MIT-style), reproduced in full below.

| Component (group:artifact) | Version |
| --- | --- |
| org.bouncycastle:bcpkix-jdk18on | 1.78.1 |
| org.bouncycastle:bcprov-jdk18on | 1.78.1 |
| org.bouncycastle:bcutil-jdk18on | 1.78.1 |

#### Bouncy Castle Licence -- full text

```
Bouncy Castle Licence
Copyright (c) 2000 - 2026 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

Please note the Bouncy Castle Licence should be read in the same way as the MIT license. Please also note this licensing model is made possible through funding from donations and the sale of support contracts.
(Source: https://www.bouncycastle.org/licence.html)
```
### 1.5 libyuv (bundled in CameraX camera-core)

`androidx.camera:camera-core:1.3.4 declares, next to Apache-2.0, a BSD Licence for
libyuv (https://chromium.googlesource.com/libyuv/libyuv). Copyright 2011 The LibYuv
Project Authors. Reproduced in full below.

#### libyuv BSD 3-Clause Licence -- full text

```
Copyright 2011 The LibYuv Project Authors. All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are
met:

  * Redistributions of source code must retain the above copyright
    notice, this list of conditions and the following disclaimer.

  * Redistributions in binary form must reproduce the above copyright
    notice, this list of conditions and the following disclaimer in
    the documentation and/or other materials provided with the
    distribution.

  * Neither the name of Google nor the names of its contributors may
    be used to endorse or promote products derived from this software
    without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```
## 2. Bundled fonts (SIL Open Font License 1.1)

The APK bundles three variable fonts from `app/src/main/res/font/`. Each is licensed
under the SIL Open Font License Version 1.1, reproduced in full below together
with its copyright notice (identical to the `OFL-*.txt` files shipped in
`app/src/main/assets/fonts/`).

| Font | File | Copyright |
| --- | --- | --- |
| Quicksand (Reserved Font Name "Quicksand") | quicksand_variable.ttf | Copyright 2011 The Quicksand Project Authors (https://github.com/andrew-paglinawan/QuicksandFamily) |
| Geist | geist_variable.ttf | Copyright 2024 The Geist Project Authors (https://github.com/vercel/geist-font.git) |
| Geist Mono | geist_mono_variable.ttf | Copyright 2024 The Geist Project Authors (https://github.com/vercel/geist-font.git) |

#### OFL-Quicksand.txt -- as shipped with the font

```
Copyright 2011 The Quicksand Project Authors (https://github.com/andrew-paglinawan/QuicksandFamily), with Reserved Font Name “Quicksand”.

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
http://scripts.sil.org/OFL


-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded, 
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```
#### OFL-Geist.txt -- as shipped with the font

```
Copyright 2024 The Geist Project Authors (https://github.com/vercel/geist-font.git)

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
https://openfontlicense.org


-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded, 
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```
#### OFL-GeistMono.txt -- as shipped with the font

```
Copyright 2024 The Geist Project Authors (https://github.com/vercel/geist-font.git)

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
https://openfontlicense.org


-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded, 
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```
## 3. Desktop agent (Rust crates)

Resolved from `agent/Cargo.lock` with `cargo tree --locked --edges normal`
for each shipping target (`x86_64-unknown-linux-gnu` and
`x86_64-pc-windows-msvc`): only crates actually enabled and linked into each
agent binary are listed (dev-dependencies such as `quircs` and
build-dependencies such as `winresource` are not linked into the shipped
binaries and are excluded; optional dependencies that no enabled feature
turns on are likewise excluded). A crate marked as shipping in both agent
binaries appears in both. License expressions are reproduced exactly as
declared in each crate's Cargo.toml; where a crate offers a choice
(`MIT OR Apache-2.0` and similar), the full texts of every offered license
are reproduced in section 3.2, and the choice is the downstream user's. The
Copyright holder(s) / authors column gives each crate's authors from its
published metadata, taken from its packaged LICENSE/COPYRIGHT files where
the metadata declares none, followed by its repository URL where published;
the license expression governs.

| Crate | Version | Copyright holder(s) / authors (+ repository where published) | License (as declared in its Cargo.toml) | Ships in |
| --- | --- | --- | --- | --- |
| ab_glyph | 0.2.33 | Alex Butler (https://github.com/alexheretic/ab-glyph) | Apache-2.0 | Linux agent |
| ab_glyph_rasterizer | 0.1.10 | Alex Butler (https://github.com/alexheretic/ab-glyph) | Apache-2.0 | Linux agent |
| adler2 | 2.0.1 | Jonas Schievink; oyvindln (https://github.com/oyvindln/adler2) | 0BSD OR MIT OR Apache-2.0 | Linux agent, Windows agent |
| ahash | 0.8.17 | Tom Kaitchuck (https://github.com/tkaitchuck/ahash) | MIT OR Apache-2.0 | Linux agent |
| arc-swap | 1.9.5 | Michal 'vorner' Vaner (https://github.com/vorner/arc-swap) | MIT OR Apache-2.0 | Linux agent |
| arrayref | 0.3.9 | David Roundy (https://github.com/droundy/arrayref) | BSD-2-Clause | Linux agent |
| arrayvec | 0.7.9 | bluss (https://github.com/bluss/arrayvec) | MIT OR Apache-2.0 | Linux agent |
| as-raw-xcb-connection | 1.0.1 | as-raw-xcb-connection Contributors (https://github.com/psychon/as-raw-xcb-connection) | MIT OR Apache-2.0 | Linux agent |
| ashpd | 0.13.13 | Bilal Elmoussaoui (https://github.com/bilelmoussaoui/ashpd) | MIT | Linux agent |
| async-broadcast | 0.7.2 | Stjepan Glavina; Yoshua Wuyts; Zeeshan Ali Khan (https://github.com/smol-rs/async-broadcast) | MIT OR Apache-2.0 | Linux agent |
| async-channel | 2.5.0 | Stjepan Glavina (https://github.com/smol-rs/async-channel) | Apache-2.0 OR MIT | Linux agent |
| async-executor | 1.14.1 | Stjepan Glavina; John Nunley (https://github.com/smol-rs/async-executor) | Apache-2.0 OR MIT | Linux agent |
| async-io | 2.6.0 | Stjepan Glavina (https://github.com/smol-rs/async-io) | Apache-2.0 OR MIT | Linux agent |
| async-lock | 3.5.0 | Stjepan Glavina (https://github.com/smol-rs/async-lock) | Apache-2.0 OR MIT | Linux agent |
| async-process | 2.6.0 | Stjepan Glavina (https://github.com/smol-rs/async-process) | Apache-2.0 OR MIT | Linux agent |
| async-recursion | 1.2.0 | Robert Usher (https://github.com/dcchut/async-recursion) | MIT OR Apache-2.0 | Linux agent |
| async-signal | 0.2.15 | John Nunley (https://github.com/smol-rs/async-signal) | Apache-2.0 OR MIT | Linux agent |
| async-task | 4.8.0 | Stjepan Glavina (https://github.com/smol-rs/async-task) | Apache-2.0 OR MIT | Linux agent |
| async-trait | 0.1.92 | David Tolnay (https://github.com/dtolnay/async-trait) | MIT OR Apache-2.0 | Linux agent |
| atomic-waker | 1.1.2 | Stjepan Glavina; Contributors to futures-rs (https://github.com/smol-rs/atomic-waker) | Apache-2.0 OR MIT | Linux agent |
| base64 | 0.22.1 | Marshall Pierce (https://github.com/marshallpierce/rust-base64) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| bitflags | 2.13.2 | The Rust Project Developers (https://github.com/bitflags/bitflags) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| bitvec | 1.1.1 | myrrlyn (Alexander Payne) (https://github.com/bitvecto-rs/bitvec) | MIT | Linux agent |
| block-buffer | 0.10.4 | RustCrypto Developers (https://github.com/RustCrypto/utils) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| blocking | 1.7.0 | smol-rs contributors (https://github.com/smol-rs/blocking) | Apache-2.0 OR MIT | Linux agent |
| bytemuck | 1.25.2 | Lokathor (https://github.com/Lokathor/bytemuck) | Zlib OR Apache-2.0 OR MIT | Linux agent, Windows agent |
| byteorder-lite | 0.1.0 | Andrew Gallant (https://github.com/image-rs/byteorder-lite) | Unlicense OR MIT | Linux agent, Windows agent |
| calloop | 0.13.0 | Elinor Berger (https://github.com/Smithay/calloop) | MIT | Linux agent |
| calloop-wayland-source | 0.3.0 | Kirill Chibisov (https://github.com/smithay/calloop-wayland-source) | MIT | Linux agent |
| cfg-if | 1.0.5 | Alex Crichton (https://github.com/rust-lang/cfg-if) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| concurrent-queue | 2.5.0 | Stjepan Glavina; Taiki Endo; John Nunley (https://github.com/smol-rs/concurrent-queue) | Apache-2.0 OR MIT | Linux agent |
| cpufeatures | 0.2.17 | RustCrypto Developers (https://github.com/RustCrypto/utils) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| crc32fast | 1.5.6 | Sam Rijs; Alex Crichton (https://github.com/srijs/rust-crc32fast) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| crossbeam-channel | 0.5.17 | The Crossbeam Project Developers (https://github.com/crossbeam-rs/crossbeam) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| crossbeam-queue | 0.3.14 | The Crossbeam Project Developers (https://github.com/crossbeam-rs/crossbeam) | MIT OR Apache-2.0 | Linux agent |
| crossbeam-utils | 0.8.23 | The Crossbeam Project Developers (https://github.com/crossbeam-rs/crossbeam) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| crypto-common | 0.1.7 | RustCrypto Developers (https://github.com/RustCrypto/traits) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| cursor-icon | 1.2.0 | Kirill Chibisov (https://github.com/rust-windowing/cursor-icon) | MIT OR Apache-2.0 OR Zlib | Linux agent, Windows agent |
| deranged | 0.5.9 | Jacob Pratt (https://github.com/jhpratt/deranged) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| digest | 0.10.7 | RustCrypto Developers (https://github.com/RustCrypto/traits) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| dlib | 0.5.3 | Elinor Berger (https://github.com/elinorbgr/dlib) | MIT | Linux agent |
| downcast-rs | 1.2.1 | Ashish Myles; Runji Wang (https://github.com/marcianx/downcast-rs) | MIT/Apache-2.0 | Linux agent |
| dpi | 0.1.2 | Jorge Aparicio (winit project) (https://github.com/rust-windowing/winit) | Apache-2.0 AND MIT | Linux agent, Windows agent |
| endi | 1.1.1 | Zeeshan Ali Khan (https://github.com/zeenix/endi) | MIT | Linux agent |
| enumflags2 | 0.7.12 | maik klein; Maja Kądziołka (https://github.com/meithecatte/enumflags2) | MIT OR Apache-2.0 | Linux agent |
| enumflags2_derive | 0.7.12 | maik klein; Maja Kądziołka (https://github.com/meithecatte/enumflags2) | MIT OR Apache-2.0 | Linux agent |
| equivalent | 1.0.3 | equivalent contributors (https://github.com/indexmap-rs/equivalent) | Apache-2.0 OR MIT | Linux agent |
| errno | 0.3.15 | Chris Wong; Dan Gohman (https://github.com/lambda-fairy/rust-errno) | MIT OR Apache-2.0 | Linux agent |
| evdev | 0.13.2 | Corey Richardson (https://github.com/cmr/evdev) | Apache-2.0 OR MIT | Linux agent |
| event-listener | 5.4.2 | Stjepan Glavina; John Nunley (https://github.com/smol-rs/event-listener) | Apache-2.0 OR MIT | Linux agent |
| event-listener-strategy | 0.5.4 | John Nunley (https://github.com/smol-rs/event-listener-strategy) | Apache-2.0 OR MIT | Linux agent |
| fastrand | 2.5.0 | Stjepan Glavina (https://github.com/smol-rs/fastrand) | Apache-2.0 OR MIT | Linux agent, Windows agent |
| fdeflate | 0.3.7 | The image-rs Developers (https://github.com/image-rs/fdeflate) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| flate2 | 1.1.11 | Alex Crichton; Josh Triplett (https://github.com/rust-lang/flate2-rs) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| flume | 0.12.0 | Joshua Barretto (https://github.com/zesterer/flume) | Apache-2.0/MIT | Linux agent, Windows agent |
| funty | 2.0.0 | myrrlyn (https://github.com/myrrlyn/funty) | MIT | Linux agent |
| futures-channel | 0.3.34 | Alex Crichton; The Tokio Authors (https://github.com/rust-lang/futures-rs) | MIT OR Apache-2.0 | Linux agent |
| futures-core | 0.3.34 | Alex Crichton; The Tokio Authors (https://github.com/rust-lang/futures-rs) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| futures-io | 0.3.34 | Alex Crichton; The Tokio Authors (https://github.com/rust-lang/futures-rs) | MIT OR Apache-2.0 | Linux agent |
| futures-lite | 2.7.0 | Stjepan Glavina; Contributors to futures-rs (https://github.com/smol-rs/futures-lite) | Apache-2.0 OR MIT | Linux agent |
| futures-macro | 0.3.34 | Alex Crichton; The Tokio Authors (https://github.com/rust-lang/futures-rs) | MIT OR Apache-2.0 | Linux agent |
| futures-sink | 0.3.34 | Alex Crichton; The Tokio Authors (https://github.com/rust-lang/futures-rs) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| futures-task | 0.3.34 | Alex Crichton; The Tokio Authors (https://github.com/rust-lang/futures-rs) | MIT OR Apache-2.0 | Linux agent |
| futures-util | 0.3.34 | Alex Crichton; The Tokio Authors (https://github.com/rust-lang/futures-rs) | MIT OR Apache-2.0 | Linux agent |
| generic-array | 0.14.7 | Bartłomiej Kamiński; Aaron Trent (https://github.com/fizyk20/generic-array.git) | MIT | Linux agent, Windows agent |
| gethostname | 1.1.0 | Sebastian Wiesner (https://codeberg.org/swsnr/gethostname.rs.git) | Apache-2.0 | Linux agent |
| getrandom | 0.2.17 | The Rand Project Developers (https://github.com/rust-random/getrandom) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| getrandom | 0.4.4 | The Rand Project Developers (https://github.com/rust-random/getrandom) | MIT OR Apache-2.0 | Linux agent |
| hashbrown | 0.17.2 | Amanieu d'Antras (https://github.com/rust-lang/hashbrown) | MIT OR Apache-2.0 | Linux agent |
| hex | 0.4.3 | KokaKiwi (https://github.com/KokaKiwi/rust-hex) | MIT OR Apache-2.0 | Linux agent |
| hmac | 0.12.1 | RustCrypto Developers (https://github.com/RustCrypto/MACs) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| if-addrs | 0.15.0 | MaidSafe Developers; Messense Lv (https://github.com/messense/if-addrs) | MIT OR BSD-3-Clause | Linux agent, Windows agent |
| image | 0.25.10 | The image-rs Developers (https://github.com/image-rs/image) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| indexmap | 2.15.0 | indexmap contributors (https://github.com/indexmap-rs/indexmap) | Apache-2.0 OR MIT | Linux agent |
| itoa | 1.0.19 | David Tolnay (https://github.com/dtolnay/itoa) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| keyboard-types | 0.8.3 | Pyfisch (https://github.com/rust-windowing/keyboard-types) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| ksni | 0.3.9 | iovxw (https://github.com/iovxw/ksni) | Unlicense | Linux agent |
| libc | 0.2.191 | The Rust Project Developers (https://github.com/rust-lang/libc) | MIT OR Apache-2.0 | Linux agent |
| libloading | 0.8.9 | Simonas Kazlauskas (https://github.com/nagisa/rust_libloading/) | ISC | Linux agent |
| linux-raw-sys | 0.12.1 | Dan Gohman (https://github.com/sunfishcode/linux-raw-sys) | Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT | Linux agent |
| linux-raw-sys | 0.4.15 | Dan Gohman (https://github.com/sunfishcode/linux-raw-sys) | Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT | Linux agent |
| lock_api | 0.4.14 | Amanieu d'Antras (https://github.com/Amanieu/parking_lot) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| log | 0.4.35 | The Rust Project Developers (https://github.com/rust-lang/log) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| mdns-sd | 0.23.0 | Han Xu (https://github.com/keepsimple1/mdns-sd) | Apache-2.0 OR MIT | Linux agent, Windows agent |
| memchr | 2.8.4 | Andrew Gallant; bluss (https://github.com/BurntSushi/memchr) | Unlicense OR MIT | Linux agent, Windows agent |
| memmap2 | 0.9.12 | Dan Burkert; Yevhenii Reizner; The Contributors (https://github.com/RazrFalcon/memmap2-rs) | MIT OR Apache-2.0 | Linux agent |
| miniz_oxide | 0.8.9 | Frommi; oyvindln; Rich Geldreich (https://github.com/Frommi/miniz_oxide/tree/master/miniz_oxide) | MIT OR Zlib OR Apache-2.0 | Linux agent, Windows agent |
| miniz_oxide | 0.9.1 | Frommi; oyvindln; Rich Geldreich (https://github.com/Frommi/miniz_oxide/tree/master/miniz_oxide) | MIT OR Zlib OR Apache-2.0 | Linux agent, Windows agent |
| mio | 1.2.6 | Carl Lerche; Thomas de Zeeuw; Tokio Contributors (https://github.com/tokio-rs/mio) | MIT | Linux agent, Windows agent |
| moxcms | 0.8.2 | Radzivon Bartoshyk (https://github.com/awxkee/moxcms.git) | BSD-3-Clause OR Apache-2.0 | Linux agent, Windows agent |
| muda | 0.22.2 | Tauri Programme within The Commons Conservancy (https://github.com/tauri-apps/muda) | Apache-2.0 OR MIT | Linux agent, Windows agent |
| nix | 0.29.0 | The nix-rust Project Developers (https://github.com/nix-rust/nix) | MIT | Linux agent |
| num-conv | 0.2.2 | Jacob Pratt (https://github.com/jhpratt/num-conv) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| num-traits | 0.2.19 | The Rust Project Developers (https://github.com/rust-num/num-traits) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| once_cell | 1.21.4 | Aleksey Kladov (https://github.com/matklad/once_cell) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| ordered-stream | 0.2.0 | Daniel De Graaf; Zeeshan Ali Khan (https://github.com/danieldg/ordered-stream) | MIT OR Apache-2.0 | Linux agent |
| owned_ttf_parser | 0.25.3 | Alex Butler (https://github.com/alexheretic/owned-ttf-parser) | Apache-2.0 | Linux agent |
| parking | 2.2.1 | Stjepan Glavina; The Rust Project Developers (https://github.com/smol-rs/parking) | Apache-2.0 OR MIT | Linux agent |
| pastey | 0.2.3 | Aditya Kumar; David Tolnay (https://github.com/as1100k/pastey) | MIT OR Apache-2.0 | Linux agent |
| pem | 3.0.6 | Jonathan Creekmore (https://github.com/jcreekmore/pem-rs.git) | MIT | Linux agent, Windows agent |
| percent-encoding | 2.3.2 | The rust-url developers (https://github.com/servo/rust-url/) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| pin-project-lite | 0.2.19 | Taiki Endo (https://github.com/taiki-e/pin-project-lite) | Apache-2.0 OR MIT | Linux agent, Windows agent |
| piper | 0.2.5 | Stjepan Glavina; John Nunley (https://github.com/smol-rs/piper) | MIT OR Apache-2.0 | Linux agent |
| png | 0.18.1 | The image-rs Developers (https://github.com/image-rs/image-png) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| polling | 3.12.0 | Stjepan Glavina; John Nunley (https://github.com/smol-rs/polling) | Apache-2.0 OR MIT | Linux agent |
| powerfmt | 0.2.1 | Jacob Pratt (https://github.com/jhpratt/powerfmt) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| ppv-lite86 | 0.2.21 | The CryptoCorrosion Contributors (https://github.com/cryptocorrosion/cryptocorrosion) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| proc-macro-crate | 3.5.0 | Bastian Köcher (https://github.com/bkchr/proc-macro-crate) | MIT OR Apache-2.0 | Linux agent |
| proc-macro2 | 1.0.107 | David Tolnay; Alex Crichton (https://github.com/dtolnay/proc-macro2) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| pxfm | 0.2.2 | Radzivon Bartoshyk (https://github.com/awxkee/pxfm) | BSD-3-Clause OR Apache-2.0 | Linux agent, Windows agent |
| qrcode | 0.15.0 | kennytm (https://github.com/kennytm/qrcode-rust) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| quick-xml | 0.41.0 | Johann Tuffe (https://github.com/tafia/quick-xml) | MIT | Linux agent |
| quote | 1.0.47 | David Tolnay (https://github.com/dtolnay/quote) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| radium | 0.7.0 | Nika Layzell; myrrlyn (https://github.com/bitvecto-rs/radium) | MIT | Linux agent |
| rand | 0.8.8 | The Rand Project Developers; The Rust Project Developers (https://github.com/rust-random/rand) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| rand_chacha | 0.3.1 | The Rand Project Developers; The Rust Project Developers; The CryptoCorrosion Contributors (https://github.com/rust-random/rand) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| rand_core | 0.6.4 | The Rand Project Developers; The Rust Project Developers (https://github.com/rust-random/rand) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| raw-window-handle | 0.6.2 | Osspial (https://github.com/rust-windowing/raw-window-handle) | MIT OR Apache-2.0 OR Zlib | Linux agent, Windows agent |
| rcgen | 0.13.2 | est31 and contributors (https://github.com/rustls/rcgen) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| reis | 0.7.1 | ids1024 (https://github.com/ids1024/reis) | MIT | Linux agent |
| ring | 0.17.14 | Brian Smith (https://github.com/briansmith/ring) | Apache-2.0 AND ISC | Linux agent, Windows agent |
| rustix | 0.38.44 | Dan Gohman; Jakub Konka (https://github.com/bytecodealliance/rustix) | Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT | Linux agent |
| rustix | 1.1.6 | Dan Gohman; Jakub Konka (https://github.com/bytecodealliance/rustix) | Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT | Linux agent |
| rustls | 0.23.49 | Joseph Birr-Pixton (https://github.com/rustls/rustls) | Apache-2.0 OR ISC OR MIT | Linux agent, Windows agent |
| rustls-pki-types | 1.16.0 | Dirkjan Ochtman (https://github.com/rustls/pki-types) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| rustls-webpki | 0.103.17 | Brian Smith (https://github.com/rustls/webpki) | ISC | Linux agent, Windows agent |
| rustversion | 1.0.23 | David Tolnay (https://github.com/dtolnay/rustversion) | MIT OR Apache-2.0 | Linux agent |
| scoped-tls | 1.0.1 | Alex Crichton (https://github.com/alexcrichton/scoped-tls) | MIT/Apache-2.0 | Linux agent |
| scopeguard | 1.2.0 | bluss (https://github.com/bluss/scopeguard) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| sctk-adwaita | 0.10.1 | Poly (https://github.com/PolyMeilex/sctk-adwaita) | MIT | Linux agent |
| serde | 1.0.230 | Erick Tryzelaar; David Tolnay (https://github.com/serde-rs/serde) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| serde_core | 1.0.230 | Erick Tryzelaar; David Tolnay (https://github.com/serde-rs/serde) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| serde_derive | 1.0.230 | Erick Tryzelaar; David Tolnay (https://github.com/serde-rs/serde) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| serde_json | 1.0.157 | Erick Tryzelaar; David Tolnay (serde project) (https://github.com/serde-rs/json) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| serde_repr | 0.1.21 | David Tolnay (https://github.com/dtolnay/serde-repr) | MIT OR Apache-2.0 | Linux agent |
| sha2 | 0.10.9 | RustCrypto Developers (https://github.com/RustCrypto/hashes) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| signal-hook-registry | 1.4.9 | Michal 'vorner' Vaner; Masaki Hara (https://github.com/vorner/signal-hook) | MIT OR Apache-2.0 | Linux agent |
| simd-adler32 | 0.3.10 | Marvin Countryman (https://github.com/mcountryman/simd-adler32) | MIT | Linux agent, Windows agent |
| slab | 0.4.12 | Carl Lerche (https://github.com/tokio-rs/slab) | MIT | Linux agent |
| smallvec | 1.16.6 | The Servo Project Developers (https://github.com/smallvec/smallvec) | MIT OR Apache-2.0 | Linux agent |
| smithay-client-toolkit | 0.19.2 | Elinor Berger; i509VCB; Ashley Wulber (https://github.com/smithay/client-toolkit) | MIT | Linux agent |
| smol_str | 0.2.2 | Aleksey Kladov (https://github.com/rust-analyzer/smol_str) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| socket-pktinfo | 0.4.3 | pixsperdavid (https://github.com/pixsper/socket-pktinfo) | MIT | Linux agent, Windows agent |
| socket2 | 0.6.7 | Alex Crichton; Thomas de Zeeuw (https://github.com/rust-lang/socket2) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| spin | 0.9.9 | Mathijs van de Nes; John Ericson; Joshua Barretto (https://github.com/mvdnes/spin-rs.git) | MIT | Linux agent, Windows agent |
| strict-num | 0.1.1 | Yevhenii Reizner (https://github.com/RazrFalcon/strict-num) | MIT | Linux agent |
| subtle | 2.6.1 | Isis Lovecruft; Henry de Valence (https://github.com/dalek-cryptography/subtle) | BSD-3-Clause | Linux agent, Windows agent |
| syn | 2.0.119 | David Tolnay (https://github.com/dtolnay/syn) | MIT OR Apache-2.0 | Linux agent |
| syn | 3.0.10 | David Tolnay (https://github.com/dtolnay/syn) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| tap | 1.0.1 | Elliott Linder; myrrlyn (https://github.com/myrrlyn/tap) | MIT | Linux agent |
| task-local | 0.1.1 | Bugen Zhao (https://github.com/BugenZhao/task-local) | MIT OR Apache-2.0 | Linux agent |
| thiserror | 1.0.69 | David Tolnay (https://github.com/dtolnay/thiserror) | MIT OR Apache-2.0 | Linux agent |
| thiserror | 2.0.21 | David Tolnay (https://github.com/dtolnay/thiserror) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| thiserror-impl | 1.0.69 | David Tolnay (https://github.com/dtolnay/thiserror) | MIT OR Apache-2.0 | Linux agent |
| thiserror-impl | 2.0.21 | David Tolnay (https://github.com/dtolnay/thiserror) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| time | 0.3.55 | Jacob Pratt; Time contributors (https://github.com/time-rs/time) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| time-core | 0.1.9 | Jacob Pratt; Time contributors (https://github.com/time-rs/time) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| tiny-skia | 0.11.4 | Yevhenii Reizner (https://github.com/RazrFalcon/tiny-skia) | BSD-3-Clause | Linux agent |
| tiny-skia-path | 0.11.4 | Yevhenii Reizner (https://github.com/RazrFalcon/tiny-skia/tree/master/path) | BSD-3-Clause | Linux agent |
| tokio | 1.54.2 | Tokio Contributors (https://github.com/tokio-rs/tokio) | MIT | Linux agent |
| tokio-macros | 2.7.2 | Tokio Contributors (https://github.com/tokio-rs/tokio) | MIT | Linux agent |
| toml_datetime | 1.1.3+spec-1.1.0 | toml-rs individual contributors (https://github.com/toml-rs/toml) | MIT OR Apache-2.0 | Linux agent |
| toml_edit | 0.25.21+spec-1.1.0 | toml-rs individual contributors (https://github.com/toml-rs/toml) | MIT OR Apache-2.0 | Linux agent |
| toml_parser | 1.1.7+spec-1.1.0 | toml-rs individual contributors (https://github.com/toml-rs/toml) | MIT OR Apache-2.0 | Linux agent |
| tracing | 0.1.45 | Eliza Weisman; Tokio Contributors (https://github.com/tokio-rs/tracing) | MIT | Linux agent, Windows agent |
| tracing-attributes | 0.1.32 | Tokio Contributors; Eliza Weisman; David Barsky (https://github.com/tokio-rs/tracing) | MIT | Linux agent |
| tracing-core | 0.1.37 | Tokio Contributors (https://github.com/tokio-rs/tracing) | MIT | Linux agent, Windows agent |
| tray-icon | 0.28.0 | Tauri Programme within The Commons Conservancy (https://github.com/tauri-apps/tray-icon) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| ttf-parser | 0.25.1 | Caleb Maclennan; Laurenz Stampfl; Yevhenii Reizner; خالد حسني (Khaled Hosny) (https://github.com/harfbuzz/ttf-parser) | MIT OR Apache-2.0 | Linux agent |
| typenum | 1.20.1 | Paho Lurie-Gregg (https://github.com/paholg/typenum) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| unicode-ident | 1.0.27 | David Tolnay (https://github.com/dtolnay/unicode-ident) | (MIT OR Apache-2.0) AND Unicode-3.0 | Linux agent, Windows agent |
| unicode-segmentation | 1.14.0 | kwantam; Manish Goregaokar (https://github.com/unicode-rs/unicode-segmentation) | MIT OR Apache-2.0 | Windows agent |
| untrusted | 0.9.0 | Brian Smith (https://github.com/briansmith/untrusted) | ISC | Linux agent, Windows agent |
| uuid | 1.29.3 | The Rust Project Developers; Ashley Mannix, Christopher Armstrong, Dylan DPC, Hunar Roop Kahlon (https://github.com/uuid-rs/uuid) | Apache-2.0 OR MIT | Linux agent |
| wayland-backend | 0.3.17 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| wayland-client | 0.31.15 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| wayland-csd-frame | 0.3.0 | Kirill Chibisov (https://github.com/rust-windowing/wayland-csd-frame) | MIT | Linux agent |
| wayland-cursor | 0.31.14 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| wayland-protocols | 0.32.13 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| wayland-protocols-plasma | 0.3.12 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| wayland-protocols-wlr | 0.3.12 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| wayland-scanner | 0.31.11 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| wayland-sys | 0.31.11 | Elinor Berger (https://github.com/smithay/wayland-rs) | MIT | Linux agent |
| windows_x86_64_msvc | 0.52.6 | Microsoft (https://github.com/microsoft/windows-rs) | MIT OR Apache-2.0 | Windows agent |
| windows-link | 0.2.1 | Microsoft (https://github.com/microsoft/windows-rs) | MIT OR Apache-2.0 | Windows agent |
| windows-sys | 0.52.0 | Microsoft (https://github.com/microsoft/windows-rs) | MIT OR Apache-2.0 | Windows agent |
| windows-sys | 0.61.2 | Microsoft (https://github.com/microsoft/windows-rs) | MIT OR Apache-2.0 | Windows agent |
| windows-targets | 0.52.6 | Microsoft (https://github.com/microsoft/windows-rs) | MIT OR Apache-2.0 | Windows agent |
| winit | 0.30.13 | The winit contributors; Pierre Krieger (https://github.com/rust-windowing/winit) | Apache-2.0 | Linux agent, Windows agent |
| winnow | 1.0.5 | winnow contributors (https://github.com/winnow-rs/winnow) | MIT | Linux agent |
| wyz | 0.5.1 | myrrlyn (https://github.com/myrrlyn/wyz) | MIT | Linux agent |
| x11-dl | 2.21.0 | daggerbot; Erle Pereira; AltF02 (https://github.com/AltF02/x11-rs.git) | MIT | Linux agent |
| x11rb | 0.13.2 | Uli Schlachter; Eduardo Sánchez Muñoz; notgull (https://github.com/psychon/x11rb) | MIT OR Apache-2.0 | Linux agent |
| x11rb | 0.14.0 | Uli Schlachter; Eduardo Sánchez Muñoz; notgull (https://github.com/psychon/x11rb) | MIT OR Apache-2.0 | Linux agent |
| x11rb-protocol | 0.13.2 | Uli Schlachter; Eduardo Sánchez Muñoz; notgull (https://github.com/psychon/x11rb) | MIT OR Apache-2.0 | Linux agent |
| x11rb-protocol | 0.14.0 | Uli Schlachter; Eduardo Sánchez Muñoz; notgull (https://github.com/psychon/x11rb) | MIT OR Apache-2.0 | Linux agent |
| xcursor | 0.3.12 | Samuele Esposito (https://github.com/esposm03/xcursor-rs) | MIT | Linux agent |
| xkbcommon | 0.8.0 | Remi THEBAULT (https://github.com/rust-x-bindings/xkbcommon-rs) | MIT | Linux agent |
| xkbcommon-dl | 0.4.2 | Francesca Frangipane (https://github.com/rust-windowing/xkbcommon-dl) | MIT | Linux agent |
| xkeysym | 0.2.1 | John Nunley (https://github.com/notgull/xkeysym) | MIT OR Apache-2.0 OR Zlib | Linux agent |
| yasna | 0.5.2 | Masaki Hara (https://github.com/qnighy/yasna.rs) | MIT OR Apache-2.0 | Linux agent, Windows agent |
| zbus | 5.19.0 | Zeeshan Ali Khan (https://github.com/z-galaxy/zbus/) | MIT | Linux agent |
| zbus_macros | 5.19.0 | Marc-André Lureau; Zeeshan Ali Khan (https://github.com/z-galaxy/zbus/) | MIT | Linux agent |
| zbus_names | 4.3.5 | Zeeshan Ali Khan (https://github.com/z-galaxy/zbus/) | MIT | Linux agent |
| zcheapstr | 1.4.0 | Zeeshan Ali Khan (https://github.com/z-galaxy/zcheapstr/) | MIT | Linux agent |
| zerocopy | 0.8.66 | The Fuchsia Authors (https://github.com/google/zerocopy) | BSD-2-Clause OR Apache-2.0 OR MIT | Linux agent, Windows agent |
| zeroize | 1.9.2 | The RustCrypto Project Developers (https://github.com/RustCrypto/utils) | Apache-2.0 OR MIT | Linux agent, Windows agent |
| zmij | 1.0.23 | David Tolnay (https://github.com/dtolnay/zmij) | MIT | Linux agent, Windows agent |
| zvariant | 5.15.1 | Zeeshan Ali Khan (https://github.com/z-galaxy/zbus/) | MIT | Linux agent |
| zvariant_derive | 5.15.1 | Zeeshan Ali Khan (https://github.com/z-galaxy/zbus/) | MIT | Linux agent |
| zvariant_utils | 4.2.0 | Zeeshan Ali Khan; turbocooler (https://github.com/z-galaxy/zbus/) | MIT | Linux agent |

### 3.1 Notes on specific crates

- `ring 0.17.14 is declared Apache-2.0 AND ISC: new code is under the ISC-style
  licence in its LICENSE file (reproduced below), BoringSSL-derived code under
  Apache-2.0 (see section 3.2) and ISC (see its LICENSE-other-bits), and
  once_cell-derived code under Apache-2.0 / MIT. Both full texts follow.
- `unicode-ident 1.0.27 is (MIT OR Apache-2.0) AND Unicode-3.0: the Unicode
  License v3 text is reproduced below next to MIT / Apache-2.0.
- `rustix / linux-raw-sys declare Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT: the
  LLVM exception text is reproduced below next to Apache-2.0 / MIT.
- `dpi 0.1.2 declares Apache-2.0 AND MIT (both texts apply).

### 3.2 License texts for the Rust crates

MIT License (canonical text; each MIT-licensed crate carries its own
copyright notice in its published metadata -- the text below is the license
that travels with those crates):

#### MIT License

```
Copyright 2018 Developers of the Rand project
Copyright (c) 2014 The Rust Project Developers

Permission is hereby granted, free of charge, to any
person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the
Software without restriction, including without
limitation the rights to use, copy, modify, merge,
publish, distribute, sublicense, and/or sell copies of
the Software, and to permit persons to whom the Software
is furnished to do so, subject to the following
conditions:

The above copyright notice and this permission notice
shall be included in all copies or substantial portions
of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF
ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED
TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A
PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT
SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY
CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
DEALINGS IN THE SOFTWARE.
```
Apache License 2.0: see the full text in section 1.1 above (identical text).

#### BSD 2-Clause License (example text as shipped by arrayref; zerocopy ships the same terms)

```
Copyright (c) 2015 David Roundy
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are
met:

1. Redistributions of source code must retain the above copyright
   notice, this list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright
   notice, this list of conditions and the following disclaimer in the
   documentation and/or other materials provided with the
   distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```
#### BSD 3-Clause License (example text as shipped by tiny-skia; subtle ships the same terms)

```
Copyright (c) 2011 Google Inc. All rights reserved.
Copyright (c) 2020 Yevhenii Reizner All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are
met:

  * Redistributions of source code must retain the above copyright
    notice, this list of conditions and the following disclaimer.

  * Redistributions in binary form must reproduce the above copyright
    notice, this list of conditions and the following disclaimer in
    the documentation and/or other materials provided with the
    distribution.

  * Neither the name of the copyright holder nor the names of its
    contributors may be used to endorse or promote products derived
    from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```
#### ISC License (ring LICENSE-other-bits text; rustls-webpki, libloading and untrusted ship ISC-style terms)

```
Copyright 2015-2025 Brian Smith.

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY
SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION
OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR IN
CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
```
#### Zlib License (as shipped by the Zlib-licensed crates in the table above)

```
(C) 2024 Trifecta Tech Foundation 

This software is provided 'as-is', without any express or implied
warranty. In no event will the authors be held liable for any damages
arising from the use of this software.

Permission is granted to anyone to use this software for any purpose,
including commercial applications, and to alter it and redistribute it
freely, subject to the following restrictions:

1. The origin of this software must not be misrepresented; you must not
   claim that you wrote the original software. If you use this software
   in a product, an acknowledgment in the product documentation would be
   appreciated but is not required.

2. Altered source versions must be plainly marked as such, and must not be
   misrepresented as being the original software.

3. This notice may not be removed or altered from any source distribution.
```
#### Unlicense (as shipped by ksni)

```
This is free and unencumbered software released into the public domain.

Anyone is free to copy, modify, publish, use, compile, sell, or
distribute this software, either in source code form or as a compiled
binary, for any purpose, commercial or non-commercial, and by any
means.

In jurisdictions that recognize copyright laws, the author or authors
of this software dedicate any and all copyright interest in the
software to the public domain. We make this dedication for the benefit
of the public at large and to the detriment of our heirs and
successors. We intend this dedication to be an overt act of
relinquishment in perpetuity of all present and future rights to this
software under copyright law.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
IN NO EVENT SHALL THE AUTHORS BE LIABLE FOR ANY CLAIM, DAMAGES OR
OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE,
ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
OTHER DEALINGS IN THE SOFTWARE.

For more information, please refer to <http://unlicense.org/>
```
#### 0BSD License (as shipped by adler2)

```
Copyright (C) Jonas Schievink

Permission to use, copy, modify, and/or distribute this software for
any purpose with or without fee is hereby granted.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN
AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT
OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
```
#### Unicode License v3 (as shipped by unicode-ident)

```
UNICODE LICENSE V3

COPYRIGHT AND PERMISSION NOTICE

Copyright © 1991-2023 Unicode, Inc.

NOTICE TO USER: Carefully read the following legal agreement. BY
DOWNLOADING, INSTALLING, COPYING OR OTHERWISE USING DATA FILES, AND/OR
SOFTWARE, YOU UNEQUIVOCALLY ACCEPT, AND AGREE TO BE BOUND BY, ALL OF THE
TERMS AND CONDITIONS OF THIS AGREEMENT. IF YOU DO NOT AGREE, DO NOT
DOWNLOAD, INSTALL, COPY, DISTRIBUTE OR USE THE DATA FILES OR SOFTWARE.

Permission is hereby granted, free of charge, to any person obtaining a
copy of data files and any associated documentation (the "Data Files") or
software and any associated documentation (the "Software") to deal in the
Data Files or Software without restriction, including without limitation
the rights to use, copy, modify, merge, publish, distribute, and/or sell
copies of the Data Files or Software, and to permit persons to whom the
Data Files or Software are furnished to do so, provided that either (a)
this copyright and permission notice appear with all copies of the Data
Files or Software, or (b) this copyright and permission notice appear in
associated Documentation.

THE DATA FILES AND SOFTWARE ARE PROVIDED "AS IS", WITHOUT WARRANTY OF ANY
KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT OF
THIRD PARTY RIGHTS.

IN NO EVENT SHALL THE COPYRIGHT HOLDER OR HOLDERS INCLUDED IN THIS NOTICE
BE LIABLE FOR ANY CLAIM, OR ANY SPECIAL INDIRECT OR CONSEQUENTIAL DAMAGES,
OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION,
ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THE DATA
FILES OR SOFTWARE.

Except as contained in this notice, the name of a copyright holder shall
not be used in advertising or otherwise to promote the sale, use or other
dealings in these Data Files or Software without prior written
authorization of the copyright holder.
```
#### Apache License 2.0 WITH LLVM-exception (as shipped by rustix / linux-raw-sys)

```

                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS

   APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "[]"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

   Copyright [yyyy] [name of copyright owner]

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.


--- LLVM Exceptions to the Apache 2.0 License ----

As an exception, if, as a result of your compiling your source code, portions
of this Software are embedded into an Object form of such source code, you
may redistribute such embedded portions in such Object form without complying
with the conditions of Sections 4(a), 4(b) and 4(d) of the License.

In addition, if you combine or link compiled forms of this Software with
software that is licensed under the GPLv2 ("Combined Software") and if a
court of competent jurisdiction determines that the patent provision (Section
3), the indemnity provision (Section 9) or other Section of the License
conflicts with the conditions of the GPLv2, you may retroactively and
prospectively choose to deem waived or otherwise exclude such Section(s) of
the License, but only in their entirety and only with respect to the Combined
Software.
```
---

Generated for Kemon issue #49 (1.0 release A7). Inventory sources:
gradle/libs.versions.toml + app/build.gradle.kts, gradlew :app:dependencies
--configuration releaseRuntimeClasspath, published POM licenses blocks (Maven
Central / Google Maven) including parent POMs, `app/src/main/assets/fonts/OFL-*.txt`,
and `cargo tree --locked --edges normal` over `agent/Cargo.lock`. Re-verify when dependencies
or versions change.

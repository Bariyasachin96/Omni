# easyvoice piper voices: float16

Converted copies of the Piper voices the Easy Voice app offers, in float16: the same
voices, weight-only, half the bytes. Each file keeps the one weight `PiperSplit` reads
as an initializer in float32, so the app can still cut a voice for streaming.

| | |
| --- | --- |
| voices | 193 |
| float32 total | 12,801,125,118 bytes |
| float16 total | 6,667,292,182 bytes |
| saved | 6,133,832,936 bytes (47.9%) |
| converted with | `fp16voice.py`, weight-only, from rhasspy/piper-voices |
| inventory | `manifest.json`: id, sizes, sha256, licence id, state, for every voice |

## Files

One model per voice at the top level of this folder, `<voice id>.fp16.onnx`, beside its
config `<voice id>.fp16.onnx.json` (unchanged, 4-5 KB): the app resolves all of a
voice's files against one base URL per catalogue entry, so both live here.

`https://huggingface.co/sachinbaria/easyvoice/resolve/main/piper-voices/<voice id>.fp16.onnx`

## Licences

From each voice's own MODEL_CARD, the metadata published beside the voice by the
catalogue the app reads. Nothing is assumed from the collection: a card that points at
a dataset instead of naming a licence, or names none, is listed as such.

| licence id | voices |
| --- | --- |
| CC0-1.0 | 65 |
| CC-BY-4.0 | 41 |
| see-url (licence not stated) | 22 |
| CC-BY-NC-SA-4.0 | 18 |
| not-stated | 15 |
| CC-BY-SA-4.0 | 9 |
| stated, unmapped | 7 |
| Apache-2.0 | 7 |
| CC-BY-NC-4.0 | 2 |
| AllRightsReserved | 2 |
| CC-BY-3.0 | 1 |
| AGPL-3.0 | 1 |
| GPL-2.0 | 1 |
| OpenRAIL-D | 1 |
| Vendor-NC | 1 |

CC-BY-NC-*, AllRightsReserved and Vendor-NC are non-commercial: `manifest.json` carries
`license.nonCommercial` for each voice, which is what the upload script filters on.

## Every voice

| voice | licence | float32 bytes | float16 bytes | float16 sha256 |
| --- | --- | --- | --- | --- |
| af_ZA-google-medium | CC-BY-4.0 | 76,768,179 | 39,432,376 | `a647e377c7ab4c2ba21fae91ffdc95c1e36a66b2c01ee6f13c5c2d5598eb90a5` |
| ar_JO-clartts-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `fb0e07e22b11340427a8bb379b5e8a33a92c157a3428fb824452211fc3656fa0` |
| ar_JO-kareem-low | see-url: licence not stated | 63,201,294 | 32,636,784 | `c015ca1a471456596298465001d4647e82b826235e40555fa5990275cc87e466` |
| ar_JO-kareem-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `1e31c1282d3ca4957ae959237358693b88b52341e5d7a690e96edc9a685d0ef1` |
| bg_BG-dimitar-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `d6a266a83da6fda9a74187113a06568b78055ceba473391a3840e4838ba1ac17` |
| bn_BD-google-medium | CC-BY-4.0 | 76,782,515 | 39,439,546 | `9240def282c43871d66a5936fd4ab794a2f883a994a07b5d37665a271dcfd45f` |
| ca_ES-upc_ona-medium | CC-BY-SA-4.0 | 63,221,984 | 32,657,474 | `2f863605a8cc753b1fd2e4c7e768d89a446f214b7ae24a3cc0b2c54e783acac9` |
| ca_ES-upc_ona-x_low | CC-BY-SA-4.0 | 20,628,813 | 11,006,305 | `f2e1934aec25cf61a7f7a105dab5ae1a08152e4e599e1785e725ed0ffe02365d` |
| ca_ES-upc_pau-x_low | CC-BY-SA-4.0 | 28,130,791 | 18,508,283 | `1855099fc0b7892a91a2308114fafd7b40ec2643c04ada3c5fb407eacf7c4a41` |
| cs_CZ-jirka-low | CC0-1.0 | 63,201,294 | 32,636,784 | `4070fa44952e576807f3cd63f0b62e450019bd91cc80935a323886243d8fc23a` |
| cs_CZ-jirka-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `d14dc08cb99ba2a4385a1f0475f32485bd41f0a0822aef41947de61de2e8ee92` |
| cs_CZ-kasandra-medium | CC-BY-4.0 | 63,511,038 | 32,944,169 | `cdd3159a905b6d1b73742b85879b60e5d66535ff363f9465b4b62b4fe03f9252` |
| cy_GB-bu_tts-medium | CC-BY-4.0 | 76,764,081 | 39,430,328 | `e8e9ef069762f95cba6ed2b227330f6d4cf1335130d364de474fc4f625a7fddd` |
| cy_GB-gwryw_gogleddol-medium | see-url: licence not stated | 63,511,038 | 32,944,169 | `14f0602be46dfe22865ec6bd150c0ca1c6b9776a8c5ec616c3e3949b1fa11cfe` |
| da_DK-talesyntese-medium | CC0-1.0 | 63,201,294 | 32,636,784 | `e694f17994105803075271737d9e4846c3ee57232ca03c99bde714821ea43f02` |
| de_DE-eva_k-x_low | see-url: licence not stated | 20,628,813 | 11,006,305 | `7ba35b1ffe9f8db5f31075b8366325b43506232ab713dbcb5563ceee523bc861` |
| de_DE-karlsson-low | see-url: licence not stated | 63,104,526 | 32,588,400 | `a55497c148dcd03d9694a9467d497caa45ed40615a44ea05a915a9506609625c` |
| de_DE-kerstin-low | CC0-1.0 | 63,104,526 | 32,588,400 | `1ebd62e5dc65cf800f49ee5aeda5695d9103478b4577e495d733a22c48286ae8` |
| de_DE-kerstin-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `22417b0f4e637c2587a2b63f186f3e55870e13818193cb3f8f7865989520484b` |
| de_DE-mls-medium | CC-BY-4.0 | 76,961,079 | 39,391,805 | `1a94897719e10661d7755ae376c68ec90c27e3efa49488e0768ac8a16d0e0846` |
| de_DE-pavoque-low | CC-BY-NC-SA-4.0 (non-commercial) | 63,104,526 | 32,588,400 | `cdaee77c7b14d05a48c7b325b98b0484d9b765fa8f433d8d0bb821117eecf2c4` |
| de_DE-ramona-low | see-url: licence not stated | 63,104,526 | 32,588,400 | `d0379370db0625f44ab9afc3e8c74b5b25a1c3c74a92c53ed3c7b33266b3541c` |
| de_DE-thorsten-high | CC0-1.0 | 113,895,201 | 58,704,285 | `d33b58ca959adf1448007f1a039c9189c46653886e7983d108b08a83c6a25f1d` |
| de_DE-thorsten-low | CC0-1.0 | 63,104,526 | 32,588,400 | `0067b21efd6dbc6770ad151171296bfde8995bc1685983ec9cb68afc2329bb7e` |
| de_DE-thorsten-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `0ec521c2cb4feaba6a968e383da7a051aee00913e99748b20867419aedb850d1` |
| de_DE-thorsten_emotional-medium | CC0-1.0 | 76,766,131 | 39,431,352 | `75c3af20ed46e12bf5abea38b9c90bd594cfef239071cabebd1f2563cc861d84` |
| el_GR-joy-medium | CC-BY-NC-4.0 (non-commercial) | 63,516,050 | 32,949,181 | `7e312852a3b2c43bebc7d6789aab48f32b0a86134e0875ed9edd1b6aba7202e2` |
| el_GR-rapunzelina-low | CC0-1.0 | 63,104,526 | 32,588,400 | `b5ce1bb3290ff323c1ef8f632dd8781fdc2aaad735ad31aaaa4fceba2b9a27c0` |
| el_GR-rapunzelina-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `a4a31d05b30ba8e842ebad5f177c7d7dfef12b72599e0e21d1b6157044e51559` |
| en_GB-alan-low | AllRightsReserved (non-commercial) | 63,104,526 | 32,588,400 | `a528d3a6d7ae35e8ad612396d4274977842889886990f93da69d5b0653ce0ec1` |
| en_GB-alan-medium | AllRightsReserved (non-commercial) | 63,221,984 | 32,657,474 | `06dc4b29747533c53c8c74871b9e23d210841c96113ae5dd20c1af3a6a10ffe3` |
| en_GB-alba-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `c57298b50925602f53217c80b0b26f21d988943dcfa6712e3501fbc7524beac0` |
| en_GB-aru-medium | CC-BY-4.0 | 76,774,323 | 39,435,448 | `64531d60e4cf3ea32307a4520b1bb1ed4cd769b713e60e8d0b500be3c095b5ed` |
| en_GB-cori-high | CC0-1.0 | 114,219,352 | 59,026,077 | `7c9245bdc1b07b07fada6e860af6a81d9223c17e88f6b1f722ce19f0750b9a8e` |
| en_GB-cori-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `9f74623ca3dbbfabb17164291011ad58f1d9dc316701ffc4716c5f122f0b5e3a` |
| en_GB-jenny_dioco-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `026061a17106abc49054985fac6c39b2ccdfde1121d095bd0e5c1809b9709b1a` |
| en_GB-northern_english_male-medium | CC-BY-SA-4.0 | 63,221,984 | 32,657,474 | `9a1dc14d70752ae58ebbfcf8207ad465889e9b25d6121d89c823e8d745fa98c2` |
| en_GB-semaine-medium | CC-BY-NC-SA-4.0 (non-commercial) | 76,757,937 | 39,427,256 | `f7d79e7dc3c218ac3377c9516bb41d8f3b21c1ff76f5434ecfd72a14a718d95e` |
| en_GB-southern_english_female-low | CC-BY-SA-4.0 | 63,104,526 | 32,588,400 | `ca4d6016aada771692eb64bc877929c405d59bdbca977361357b9006945089c9` |
| en_GB-southern_english_female-medium | CC-BY-SA-4.0 | 76,807,091 | 39,451,834 | `7f65a1fa689ba8269f30b056e4dd12589a83be40390b536b4efcd32f532c17e0` |
| en_GB-vctk-medium | CC-BY-4.0 | 76,972,979 | 39,534,778 | `f10c9a33fa4c6cce4fd6b12c3607fa6b1ae8a28586dfeb01ad0c9e799b187464` |
| en_US-amy-low | see-url: licence not stated | 63,104,526 | 32,588,400 | `50cee2f385434c29315576a1844e9ec0c19bb8664339d822c34f8c7753b24aaf` |
| en_US-amy-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `aacffdc6c209677be0bf9a2964f1a11b7fbbbd8a5940a62f1e3f17225ad423da` |
| en_US-arctic-medium | stated (unmapped) | 76,786,611 | 39,441,594 | `5f7c925e296af494f0af7e2c9cb35b0abaae965fe5642843988454ef588515b9` |
| en_US-bryce-medium | CC0-1.0 | 63,531,379 | 32,964,510 | `96f9f7ce84165d1e362735474f7b8ed7efc5eac596dd86261d78b657b5a5fd79` |
| en_US-danny-low | see-url: licence not stated | 63,104,526 | 32,588,400 | `8c7fad44179bb2f3a9800fef3fc6f3f8869c5ead05d40f1c4dd8260b514063cf` |
| en_US-hfc_female-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `720e409704adf89694d33d486cf8a8389b9c44627aeb1b90fad813447adc8274` |
| en_US-hfc_male-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `61b6cb9625b1e0319702d38fcd44b98ad8d3c71c5f213b01f45010192071051a` |
| en_US-hifi_tts_92-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `5422086613e1e3aa81b2c1056d7226292020e5c01e94bd4a011a940b8bf79e14` |
| en_US-joe-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `3993c507f109fc40641ec89a50ca66680bb4b94a5a0a48801c32c43ee4f08bed` |
| en_US-john-medium | CC0-1.0 | 63,531,379 | 32,964,510 | `f6d8696ab592cf9ba1c1ca3f7214fd7d698dbd15c89bcf8c4ddacd2fc31132c3` |
| en_US-kathleen-low | CC0-1.0 | 63,104,526 | 32,588,400 | `5821f922071ef0989ddf18e190f18ae0dd2b176d34a1549aa9483f748834440a` |
| en_US-kathleen-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `2ffa1cf5ee0a2e692eeeef736037a9dca799a6c77f940e01275962792ee0455d` |
| en_US-kristin-medium | CC0-1.0 | 63,531,379 | 32,964,510 | `b5d74bd73e55ad9f6c0e9502af86b219fa1f4a57706cd97bcf1be524176565d2` |
| en_US-kusal-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `23777630638a424ff38365ed5567b15fc350dc522c97c21e3371251ad9031d45` |
| en_US-l2arctic-medium | CC-BY-NC-4.0 (non-commercial) | 76,798,899 | 39,447,738 | `83b9a247883f690218b9549baa842a2df7bf1ea3593c6123a4fe1b561f754b6b` |
| en_US-lessac-high | stated (unmapped) | 113,895,201 | 58,704,285 | `0dbf6c18c6b4dfb507d9a770ebe891ee4f7b9c9dad59db34988ac19b0d0c461e` |
| en_US-lessac-low | stated (unmapped) | 63,201,294 | 32,636,784 | `c6707489399c6cd0606c8e5ec83b870acf751851ecf0b9cbc721cf3f088d813b` |
| en_US-lessac-medium | stated (unmapped) | 63,201,294 | 32,636,784 | `1cd3dcd2b35914a0ecee61d28ce35e2445343d705e5b127ebe92d615a6000de5` |
| en_US-libritts-high | CC-BY-4.0 | 136,673,811 | 73,579,830 | `cfa32eb386be50b45d7c7668d1cbba0184ef31bff645a29b89d81e2fc953d947` |
| en_US-libritts_r-medium | CC-BY-4.0 | 78,580,914 | 40,328,633 | `e865b2532982bd8588e5d38eaf3434dc5f9be9de996e4293cc5b2ac689c76a5c` |
| en_US-ljspeech-high | CC0-1.0 | 114,199,011 | 59,005,736 | `eee67bb9de566f3e6048bd0fb614d4699019edf4e8dbfce46bc8c25b79adab5e` |
| en_US-ljspeech-medium | CC0-1.0 | 63,531,379 | 32,964,510 | `fd13bb56ef0f6e52f437ed6264b60883b3213b615c378175d2379105ef87e4d2` |
| en_US-mike-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `53e3318da01a6b7b7f2b6f1726502dbd8317d0fabec8e25a15411d0309f85837` |
| en_US-norman-medium | CC0-1.0 | 63,531,379 | 32,964,510 | `a1e8a8edb2f99303c8a9d0e5be9fd80ca96304e60e4de51ffa5eb909f387c668` |
| en_US-reza_ibrahim-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `85f5058435bf288b06c71ee16b45caf14760134fbe322de2e11c47d3c7d30e5e` |
| en_US-ryan-high | CC-BY-NC-SA-4.0 (non-commercial) | 120,786,792 | 65,643,238 | `5aa3de6df4a8eccaf70e42ee03b38866baf2b4c9868d7bc426fcc3a5f9383de2` |
| en_US-ryan-low | CC-BY-NC-SA-4.0 (non-commercial) | 63,104,526 | 32,588,400 | `a8fe8142cb77aa9ea43595b92f38a3f6254110c188a9902c6a3d879bcd5aada6` |
| en_US-ryan-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `9f471877a51f2127a654a5f133eaa7631ab6a8c10acbea3a83a65f76eb2f5c1b` |
| en_US-sam-medium | Apache-2.0 | 63,221,984 | 32,657,474 | `6909291fc1432ae48678b74bc86bf80947ef544a0ff1fd3d097ad78ce18b32a5` |
| es_AR-daniela-high | CC-BY-4.0 | 114,199,011 | 59,005,736 | `b19249ec73c3e960282a02f63d91d5c58f752fa526b66aed5e1bfb9979768219` |
| es_ES-carlfm-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `179c3ce59f8b16d71fc3e22501ddf80de2ccbeb391238c4566536ca7b75de722` |
| es_ES-davefx-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `001e1c9bd0824e16bf025fa6fef6c626f726025c3a4e225d48b847996ad9ac41` |
| es_ES-sharvard-medium | CC-BY-3.0 | 76,753,841 | 39,425,208 | `0c816ae01820c0f6ded20156cb88c466a9341baf6435510057173242db202ebb` |
| es_MX-ald-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `55f1683491bc0c8a4af8cd0802ff37f04a6cf76776231c62194148a6687565e1` |
| es_MX-ald-x_low | not-stated | 20,986,952 | 11,337,893 | `54300b744de68e810b470156ea1ea638347147960e2131fdfc62d40f9a26aa7b` |
| es_MX-claude-high | Apache-2.0 | 63,122,309 | 32,555,523 | `9f2b1b9492c8c4491934c38ac9afe76d7013649d76657efe111fdd0f54fe5145` |
| et_EE-news-medium | CC-BY-4.0 | 76,757,937 | 39,427,256 | `781d4da006551936e5be315ceab5a6b7cf4d089939b774ec3ca9e584acb98a1a` |
| eu_ES-antton-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `0fe34800e35e7645091b4c48d8ad992e4387b75a2219312450706148327f3e10` |
| eu_ES-maider-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `0f24e4c86bc5551e3f64904cc007093d5f09dc81dc9f2016f2e4b958fb783c21` |
| fa_IR-amir-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `7447388c39c04e9099614090ccfa5d60095d583e27c7844119772e739870b18c` |
| fa_IR-ganji-medium | CC0-1.0 | 63,516,050 | 32,949,181 | `b15e78d2a784cc58c41cccb6d4745b571bb34c61cd1cadf0922fbad07c32aaeb` |
| fa_IR-ganji_adabi-medium | CC0-1.0 | 63,516,050 | 32,949,181 | `81d689ef8f25881fa9a91785e8514519245c9040c79b88f754bac9fd371ff985` |
| fa_IR-gyro-medium | see-url: licence not stated | 63,122,309 | 32,555,523 | `0118329c320f77251d55b3bfba97cc1aa95a04057e517c027790844d7af9b8ae` |
| fa_IR-magnoliasis-medium | stated (unmapped) | 63,221,984 | 32,657,474 | `d70dc1ba13ff6096e7365d8210abc3a1937ede67848373ed9189ef16e28f4e15` |
| fa_IR-reza_ibrahim-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `85f5058435bf288b06c71ee16b45caf14760134fbe322de2e11c47d3c7d30e5e` |
| fi_FI-harri-low | CC0-1.0 | 69,795,191 | 39,279,065 | `3eae6bf3dbd4a67dd9304126ef360145e5be6f61f9d4468d3f2d9230b753ecd2` |
| fi_FI-harri-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `42be21e18431f57bf8cc2506115a1091a972656dc392054834c509bc304dd327` |
| fr_FR-gilles-low | CC0-1.0 | 63,104,526 | 32,588,400 | `b28eee55382b373e71db77ddde16524c8d8afdd648743d7ca99a1be0054a79a0` |
| fr_FR-mls-medium | CC-BY-4.0 | 76,733,750 | 39,278,140 | `aa31862527fa8c077be4b6e87bf4c234f5cc4f7b878a3afb55bc6f1d1a23e73c` |
| fr_FR-siwis-low | CC-BY-4.0 | 28,130,791 | 18,508,283 | `74fdbad46b7983ca59b24a9d01a513fce14d2a383e048c893e0a2036a419b475` |
| fr_FR-siwis-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `fc60a7203b9e3fd0acb7496ae31751616468605ded48d056a1970403b279e527` |
| fr_FR-tom-medium | AGPL-3.0 | 63,511,038 | 32,944,169 | `51808223da96dc34d3fd5216be9bb2cb94c258381fbbca91aa66d7fb6dbd1336` |
| fr_FR-upmc-medium | CC-BY-SA-4.0 | 76,753,841 | 39,425,208 | `29b35c39a9868e55602b6c64a6b925a028612c0b935a2028bbf0f1aba01250c8` |
| gu_IN-arjun-medium | not-stated | 63,516,051 | 32,949,182 | `42015d11155dbb3c69df436c91a96c914bcff91b5c19225d857dcc4c183abbb4` |
| gu_IN-google-medium | CC-BY-4.0 | 76,821,427 | 39,459,002 | `99bb38229636c34ed5e1fec3fbc448982fd3b7b69657aba04cbd84c9de508555` |
| gu_IN-nita-medium | not-stated | 63,516,051 | 32,949,182 | `cd98e9034ac86e22d56a7d8f800d71126accda2e8c66053298db770aedb4ffe2` |
| he_IL-saspeech-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `0f1cf1a6ee3e235598f61598ec5be64d26cf50108380e2c37b830b31194b9513` |
| hi_IN-pratham-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,516,050 | 32,949,181 | `2d0807139dc4754a4fb6edd764f1217d4598a49f89244e7e41fc83efe7398f9a` |
| hi_IN-priyamvada-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,516,050 | 32,949,181 | `13097c91140f4e01b94e8e26eb0e71fd422c5063d24c6589334bf2df4a8056f2` |
| hi_IN-rohan-medium | stated (unmapped) | 63,221,984 | 32,657,474 | `62650fa60d9cf6d6ccb2b5be6e21ea73dacdfa1309d61c36c81425b99813cda4` |
| hu_HU-anna-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `0db644bc9843701c6b0002b4055988270e764554376c2bd765726fac5939ac92` |
| hu_HU-berta-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `a5d6e50de55dc601ea73423fc59c6ddddc012a2dabd6372bc3b75a9ca07191df` |
| hu_HU-imre-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `629294e6f7f8923cca33bf96a43fa278a7394148988ecc3d5d06870c74eded78` |
| hy_AM-gor-medium | GPL-2.0 | 63,511,038 | 32,944,169 | `dce8e9cfa4e14846af88467595d27711c035cd119e6de889eda4343a8812a586` |
| id_ID-news_tts-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `f74e0220390bef306431da2a99d15341d3d9ad1d10470fe3bbc0327e05e80de4` |
| is_IS-bui-medium | see-url: licence not stated | 76,495,465 | 45,977,063 | `7ec730e1dfcd35a411589ea7c5fef85a74c3c0257d5b3f620b019a2e205ff777` |
| is_IS-salka-medium | see-url: licence not stated | 76,495,465 | 45,977,063 | `d91a4ef6431c3862848bdabe340219d1ff1b87050db1b0f88a2bbc7f588aa7e7` |
| is_IS-steinn-medium | see-url: licence not stated | 76,495,465 | 45,977,063 | `e566cfde4bab5e1bade7e9128cdf7b2bf0f8f5e7b66b65072f518c08015d47f7` |
| is_IS-talromur-medium | CC-BY-4.0 | 76,757,937 | 39,427,256 | `76aaca16db019da4dd9f480ad35fe444d81b8b2c6133763d693680e3d0f33a8a` |
| is_IS-ugla-medium | see-url: licence not stated | 76,495,465 | 45,977,063 | `8653ebcbb2d489d235fb439e245c6df3353a9d851d5425d48296abe52dff64cd` |
| it_IT-paola-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `c9fbb61ad10940c8daab98a8150b4dbd093041727a9ae69a176076bf91cf3c87` |
| it_IT-riccardo-x_low | see-url: licence not stated | 28,130,791 | 18,508,283 | `2f1ab6fe1a5f3a92d580b9bc1adaa836a41cfa692c7b31508149c0e4cd0920ac` |
| it_IT-serena-high | CC-BY-4.0 | 114,204,024 | 59,010,749 | `533746fba59aa55938cace2fb78b52b7dffce7de62056ac4455272065174865e` |
| it_IT-serena-medium | CC-BY-4.0 | 63,516,051 | 32,949,182 | `e2f0063661604a2f8ee257c36b62be20b34614faf8e505fcf40dd74701951164` |
| ja_JP-hi_fi_captain-medium | CC-BY-NC-SA-4.0 (non-commercial) | 76,753,841 | 39,425,208 | `885233ebc7580209f144239a10e1e5ae361f9a3ed05bec94f31fc0afdeb5407a` |
| ja_JP-kokoro-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `86dccca60c130f2ce39afc286b596e0e491bd04dda85e13e8658c99988c3f8a9` |
| ka_GE-natia-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `a419fc6050a1f98f383cbc6d01b30364509395dcf726931a3a6a2e7dd378b046` |
| kk_KZ-iseke-x_low | CC-BY-4.0 | 28,130,791 | 18,508,283 | `0bbd7e896efbdb2532b128f036310dd338bb65f621889d86da6b0b2e701e6c8b` |
| kk_KZ-issai-high | CC-BY-4.0 | 127,864,258 | 65,690,851 | `5e4f8ab108bcf4d6170d6c317cb40a7b2efe8e72f6cc90f25cb7dce639f1f9a8` |
| kk_KZ-raya-x_low | CC-BY-4.0 | 28,130,791 | 18,508,283 | `ac17281f686bb9e81c6e2bab9563174879545d3e570a080ff80fa462d456fa12` |
| kn_IN-google-medium | CC-BY-4.0 | 76,841,907 | 39,469,242 | `7affd37e213d3045f5d4154ef3dbfe414ba1fac1c6bdf29f2304e07844a56c04` |
| ko_KR-kss-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `8c24df59111ec71375a2c6ab6d3f213b3d0a736326ab72e3d597868ed537bcd4` |
| ku_TR-berfin_renas-medium | not-stated | 77,060,307 | 39,735,931 | `0e48f347486adc010a6a4711327addf5bc4b7b8067c18b0c6defb68ae22f8811` |
| lb_LU-marylux-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `c0395d542e0c40632478b6d4159eb6bb4b131a273375ee1ceda228de717556e1` |
| lt_LT-ingute-medium | OpenRAIL-D (non-commercial) | 63,516,051 | 32,949,182 | `8d315d957ffa6ada38525ea9248d0096dacd46583d18273c6fc3a3140d143295` |
| lt_LT-reginute1-medium | CC-BY-4.0 | 63,516,051 | 32,949,182 | `0359d13889ab95602e2be691239f7d9eb2e2dc622f7a95da4c9141da23d77545` |
| lv_LV-aivars-medium | CC0-1.0 | 63,511,038 | 32,944,169 | `917aff835aa1089a568c5dcbc9e38ecd287cf5e579ecca993617a57b53538e2c` |
| ml_IN-arjun-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `2dd59ab5cecbeae24db2c7b29515b02ee8dd07b7c690a52741282a57311d8e33` |
| ml_IN-google-medium | CC-BY-4.0 | 76,827,571 | 39,462,074 | `4db92160e3953ab9a9172c864f5d00435e710e63125398a2dcc8b910478d85ff` |
| ml_IN-meera-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `3e9eb8afcccbf204341d3281279959089be27b7577e87f9bec8e7abe465795fb` |
| mr_IN-google-medium | CC-BY-4.0 | 76,768,179 | 39,432,376 | `65315b84871d340c0cc67a239c7895f6b14a04dfb667dc43ac9fce47ef796873` |
| ne_NP-chitwan-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `bf8986f830c417d05e52ae22689eb5a008a248072234169db2e286357961d11b` |
| ne_NP-google-medium | CC-BY-SA-4.0 | 76,786,611 | 39,441,594 | `d198738f54df1d5b79d9d4732b6148f6d2354b2d84677b713db7cd999d1ee781` |
| ne_NP-google-x_low | CC-BY-SA-4.0 | 27,693,157 | 14,540,518 | `c2d4920d11d12e064ac796dddbbaa0adb243511fd250725b74b326b4aed54c77` |
| nl_BE-flemishguy-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `95c9af26c617fd69385629c29be41f2320d0545219fad1f30f2c409b80d20aa9` |
| nl_BE-nathalie-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `394379e0f2e7d486e7e01cfbeef078292b7b0ea338b995abc806c69623db68bf` |
| nl_BE-nathalie-x_low | CC0-1.0 | 20,628,813 | 11,006,305 | `73d8c728b0889d231ff40a22e83bde75f43cfe06708b15cafa7ad4e76141057a` |
| nl_BE-rdh-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `9de3adcdb86bcdc7a11736c32c0b4b38a1d689073192d3d7e4520ec4ca49f6ce` |
| nl_BE-rdh-x_low | CC0-1.0 | 20,628,813 | 11,006,305 | `4fbcad1f6abec66c24a5fa58e090bc82b255b6ea09d82c99d307c2501e41405d` |
| nl_NL-alex-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `f6d752d1f5898d34e9ab6fc2ad2f1118d046ce9ad6a7b523a0779b5fe4710f2e` |
| nl_NL-mls-medium | CC-BY-4.0 | 76,584,246 | 39,203,388 | `855ea55de3b2cb0fa828ef6f3bd687b8c94770b915e11f5f14d2b5542f0f27b7` |
| nl_NL-pim-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `b856a5629e1e1a047dd29b998f72a3c36d444e1fbd3f2b6e2c2e3b3a6ed671bb` |
| nl_NL-ronnie-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `7eeefad8c5ac874298e8cd42e536be2598223db6bf6de2ff5bee818345660ba0` |
| no_NO-nvcc-medium | CC0-1.0 | 76,770,227 | 39,433,400 | `0e1015c0c8706c76cf9d784d6b9e0e21742b026685b68adda348b9d9840abbfa` |
| no_NO-talesyntese-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `37713306d605bd40eb4b73f0dddc1e51e4e790186d3ab4e300e30cd071b300b1` |
| or_IN-ananya-medium | not-stated | 63,516,051 | 32,949,182 | `c608f3ce27f58c846059a9248bee82c3c0f6576a8b7b8b99ba883729f1bea607` |
| pl_PL-darkman-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `5de19e43268791435ac375395964572fd34a0fe36d40a43a039ab405b4c6d29b` |
| pl_PL-gosia-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `acdb725f8ab431078d56c0b7d172f9731fad74c3c5b8873ba4ad55db882150d1` |
| pl_PL-mc_speech-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `df88a138d560781dcb64d6ded7b13df99554000633584ea136b849494bf3f571` |
| pt_BR-cadu-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `b71f1dce0a33cec6b0e992184a9bd2e2aa873874289b80b066ca52159f984714` |
| pt_BR-edresson-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `257ac3f730e58757323ae26074cf4b36898e08028f5abcac4f6f23ce5f1f67e1` |
| pt_BR-faber-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `c4f628c99b3fe73a87f63348851ce90aebf9e29e5af0c652c099b52146cec18a` |
| pt_BR-jeff-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `87f698741d2a04e69f03b7c9d006ba3a4e611d97c1d5523a58984470e424d634` |
| pt_PT-tugão-medium | not-stated | 63,221,984 | 32,657,474 | `8c0eb11334adf4850a557e9ffe4007a9427950c89d197f77b271f7e477b50181` |
| ro_RO-mihai-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `8f7b8c4d02795913d8acd1f9dd2b1fb8458f1f93d07c0bee017b87a222a1dc67` |
| ru_RU-denis-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `7098c7d6530e8c754c281347b286a5468d38a9ff26b9fd2655e443ff50e81294` |
| ru_RU-dmitri-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `1ec9d10752f85dadfb38378efb0971a7ee4b0653969be1d5067d4d1b38399a7b` |
| ru_RU-irina-medium | not-stated | 63,221,984 | 32,657,474 | `b2e4b157fbe712fb5d60d86c72e578d877aa4314b082b731f680fa17714f29fc` |
| ru_RU-natasha-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `fec45e25810ccb3696a4bac3480e9ed08f7ea197586004d663e415f135e9d6c7` |
| ru_RU-ruslan-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `34c8776c6065192a26d9ab0e0abe5fb8e382e00f2e1e44a46dc927acf0b189a1` |
| si_LK-google-medium | CC-BY-4.0 | 76,772,275 | 39,434,424 | `14b32571f02ff31ecf15c9c5e455750e5daf4a3163a6c9dff7847ced0869fb44` |
| sk_SK-lili-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `f2d7727ab5adb6276ac1272cd3ddf9fce0cef9347c0d3e79d0a5435d17148d5f` |
| sl_SI-artur-medium | CC-BY-4.0 | 63,200,492 | 32,635,982 | `a0b52bd31079c685ec77e336d0478f3e91784d171bb80b28da6f3792d27496c5` |
| sq_AL-edon-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `d2bc0b5a4ff93ccf2e409d920df97380026c734460b72bcae04f92b8eecd4ae4` |
| sr_RS-serbski_institut-medium | CC-BY-NC-SA-4.0 (non-commercial) | 76,753,841 | 39,425,208 | `22634ea48f6c4f27954113a6feb8a1ba9edee43e3e4fe90d733a41ffe6f403dd` |
| sv_SE-alma-medium | not-stated | 63,434,611 | 32,916,126 | `52ecbc18ad4cd4a019f6c8e41f26a74e19ea669edfa2657a3d50555f1ee89813` |
| sv_SE-lisa-medium | not-stated | 63,511,038 | 32,944,169 | `7f406a76c8f3ac19e62e6a50fc8f53d039cd0501cdbd79a16a7f0cf0cb6e15bb` |
| sv_SE-nst-medium | CC0-1.0 | 63,104,526 | 32,588,400 | `40699404099a295ca75fb60855d24738c65021130d7daeafeffe5f307e98d993` |
| sw_CD-lanfrica-medium | see-url: licence not stated | 63,221,984 | 32,657,474 | `565edb8f10447a78a331792efca07d559eb41c3b0672cd32e51eeb06732df543` |
| ta_IN-google-medium | CC-BY-4.0 | 76,831,667 | 39,464,122 | `8a94b0322f24d1139fe7c538914ec0b7a3eb87f07d00dc8ca5d22f22553d6978` |
| te_IN-google-medium | CC-BY-4.0 | 76,829,619 | 39,463,098 | `97a5a4228891ad0719763e4e794dfcfc65ba3d3caf095e4adaa4694b1a2bcd84` |
| te_IN-maya-medium | stated (unmapped) | 63,221,984 | 32,657,474 | `70ee3cdd67f819b95fb93325211c43f875771f8381663f6c0d62496aa25ad509` |
| te_IN-padmavathi-medium | CC-BY-4.0 | 63,516,050 | 32,949,181 | `04aa0b2a12e41c2b9bc611e202b840b0280385b8f6fed42c25efeb4765df829e` |
| te_IN-venkatesh-medium | CC-BY-4.0 | 63,516,050 | 32,949,181 | `6144a69f036d2f8d95a1985b37485dc2a700f48dc2c3be4035821182b0415e4c` |
| th_TH-tsync2-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `fa291014bf4ddeeebd4193efa537f5133011e6736747b651b01ddb3e7b1b3cbb` |
| tl_PH-filipino-medium | not-stated | 63,516,051 | 32,949,182 | `fe3a1036976b2e78fce54969b1592f85024617c498769cdb802f09b63448a106` |
| tr_TR-dfki-medium | CC-BY-NC-SA-4.0 (non-commercial) | 63,221,984 | 32,657,474 | `1a3117e2974bcfd1fc4a204f37199440422d5c2fdbf473d03fc9869fe2667076` |
| uk_UA-lada-medium | Apache-2.0 | 63,221,984 | 32,657,474 | `5cb92c6dded06263bdc1fb8985c0bc68362de60682fab47c427c3b230e2ceb7f` |
| uk_UA-lada-x_low | Apache-2.0 | 20,628,813 | 11,006,305 | `ce7ea5f2adc6dea31114d66fd50230a5ea64b517d759da792f0b3e4306b89ce2` |
| uk_UA-mykyta-high | Apache-2.0 | 114,204,024 | 59,010,749 | `5ff790c0dc951d106784a911fb55067f05896dfb9d9431ea99b73ff7b9d9280b` |
| uk_UA-oleksa-high | Apache-2.0 | 114,204,024 | 59,010,749 | `eafb35732ee085826a6977934b574d2235730faa400dd06156b9a0961861984c` |
| uk_UA-tetiana-high | Apache-2.0 | 114,204,024 | 59,010,749 | `f7713032591cceaefc5a0e21cede63e6f3591b78f0285f47e2c3b47ab8e06c84` |
| uk_UA-ukrainian_tts-medium | CC0-1.0 | 76,735,663 | 39,406,006 | `630df1aa2f6e5445cbb3b5ac8becfe36a00cd154f2b38e2152a27e0c0258847d` |
| ur_PK-aegis_female-medium | not-stated | 63,515,589 | 32,948,021 | `b81a08d119e8f93318a8b6a17a4e2567539d6b7f30667dbec826469d1ec546e8` |
| ur_PK-fasih-medium | not-stated | 64,832,023 | 34,250,270 | `144d5295bd317f31d7d16c5d70408739b2b7c352e5412afcf1170c9b45c63a65` |
| vi_VN-25hours_single-low | not-stated | 63,104,526 | 32,588,400 | `f8b22ec89bad5feebb2e1fc0a1f8a789dde0076108abe4ea512879c49af7d511` |
| vi_VN-vais1000-medium | CC-BY-4.0 | 63,221,984 | 32,657,474 | `5bda6aa9b71d34616d2177fa7211a7cdf07f8fc03e67f7778f43793ac234dbe0` |
| vi_VN-vivos-x_low | CC-BY-NC-SA-4.0 (non-commercial) | 27,789,413 | 14,588,646 | `50939cc4465a14070115f7b36b8fcd9a1065de9febf1a0bf133103aecae6d030` |
| zh_CN-chaowen-medium | CC0-1.0 | 63,221,984 | 32,657,474 | `de55dccdb7b3cc735a36ad59d2bd73b97e55519abd8ad9a31bab7d31daf6e207` |
| zh_CN-huayan-medium | not-stated | 63,201,294 | 32,636,784 | `c6f6051126eeca1d6b55c3cec18dc15c2ee6aca95bac0187b7d8899a44a27798` |
| zh_CN-huayan-x_low | not-stated | 20,628,813 | 11,006,305 | `c08dd6098e617d52601ce41007a900caa10b343e0cf9fce5781048756731c5fe` |
| zh_CN-xiao_ya-medium | Vendor-NC (non-commercial) | 63,221,984 | 32,657,474 | `616003b0292e246721fbfb79e34a3fed2e083ee69e965d19b3c3c9d83c4aba64` |


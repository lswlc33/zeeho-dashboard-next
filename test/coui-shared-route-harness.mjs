// Dependency stubs only identify the pinned interfaces during pure offline logic tests.
// Full COUI and serialization integration is checked by the platform/common Gradle build.
import path from 'node:path';
import { fileURLToPath } from 'node:url';
export const sharedRouteSource = path.resolve(path.dirname(fileURLToPath(import.meta.url)),
  '../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/navigation/CouiRoute.kt');
export const sharedRouteStubs = {
  'NavKey.kt': `package io.github.suqi8.coui.kmp.nav.core
interface NavKey`,
  'Serializable.kt': `package kotlinx.serialization
@Target(AnnotationTarget.CLASS) annotation class Serializable`,
};

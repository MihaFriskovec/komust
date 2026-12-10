package io.komust.compiler

import io.komust.compiler.ir.KotlinIrCompat
import io.komust.compiler.ir.PluginDiagnostics
import java.io.IOException
import java.nio.file.Path
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment

/**
 * The mutation surface's IR pass.
 *
 * It weaves komust's **full default operator catalog** (ADR-0001, #29) into the
 * module with the compile-once model: each site becomes
 * `if (mutantActive("<id>")) <mutant> else <original>`, both branches in one
 * compilation, flipped at run time through [io.komust.runtime.MutantRegistry].
 * Every woven site is recorded as a [WovenMutant] keyed
 * `(file, line, col, token, ordinal)` and carrying its enclosing binary class
 * name.
 *
 * The [config] narrows the catalog to the operators the Gradle plugin's
 * `operators { enable / disable }` DSL left on; [scopeFilter] narrows the sites
 * to those whose nearest enclosing member declaration intersects a changed range
 * (#30, ADR-0002 §3). With no `scope.json` the whole module is woven.
 *
 * The traversal, operand-kind lookups, skip-list guards and IR construction all
 * live behind the compat-shim seam ([KotlinIrCompat.weaveMutations]); this class
 * only orchestrates and reports. Per the seam rule it imports only the SPI
 * interface it implements and its `generate` signature.
 */
internal class KomustIrGenerationExtension(
    private val diagnostics: PluginDiagnostics,
    private val config: OperatorConfig,
    private val scopeFilter: MutationScopeFilter,
    private val manifestPath: String? = null,
    private val sourceRoot: Path? = null,
) : IrGenerationExtension {

    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val module = KotlinIrCompat.moduleName(moduleFragment)
        val woven = KotlinIrCompat.weaveMutations(moduleFragment, pluginContext, diagnostics, config, scopeFilter, sourceRoot)

        for (mutant in woven) {
            diagnostics.info(
                "komust-mutant id=${mutant.id} op=${mutant.operator.slug} class=${mutant.binaryClassName} " +
                    "startOffset=${mutant.startOffset} path=${mutant.filePath} desc=${mutant.description}",
            )
        }
        diagnostics.info(
            "komust: woven ${woven.size} mutant(s) over module '$module' — compile-once / runtime-switched",
        )

        // The mutation manifest — the engine's slice of the input contract (#38,
        // ADR-0005). A per-source-set compilation each writes its own; the
        // Gradle plugin points every mutation compilation at a distinct path.
        manifestPath?.let { path ->
            try {
                MutationManifestWriter.write(path, woven)
            } catch (failure: IOException) {
                diagnostics.error("komust: could not write the mutation manifest to '$path' (${failure.message})")
            }
        }
    }
}

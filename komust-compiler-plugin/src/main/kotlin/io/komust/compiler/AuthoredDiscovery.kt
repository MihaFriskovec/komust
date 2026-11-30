package io.komust.compiler

import io.komust.compiler.ir.KotlinIrCompat
import io.komust.scope.AuthoredCatalog
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import java.nio.file.Path

internal enum class AuthoredOperator(val slug: String, val experimental: Boolean = false) {
    ARITHMETIC("arithmetic"),
    RELATIONAL("relational"),
    RANGE("range-endpoint"),
    LOGIC("boolean-logic"),
    ELVIS("elvis-default", experimental = true),
    CAST("safe-cast"),
    BRANCH("exhaustive-branch"),
    ARGUMENT("argument-omission"),
    COPY("copy-argument-omission"),
}

internal class AuthoredDiscovery(
    private val output: Path,
    private val root: Path,
    private val module: String,
    private val sourceSet: String,
    private val scope: MutationScopeFilter,
    private val enabled: List<String>,
    private val disabled: List<String>,
    private val experimental: Boolean,
) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val operators = AuthoredOperator.entries.filterTo(mutableSetOf()) {
            val onByTier = it != AuthoredOperator.RELATIONAL && (!it.experimental || experimental)
            (it.slug in enabled || onByTier) && it.slug !in disabled
        }
        AuthoredCatalog.write(
            output,
            KotlinIrCompat.discoverAuthoredEdits(moduleFragment, pluginContext.irBuiltIns, root, module, sourceSet, scope, operators),
        )
    }
}

// Run the scoped production scenarios with the same controlled Android/identity boundaries.
process.argv.push('--monitor');
await import('./coui-notification-identity-contract.mjs');

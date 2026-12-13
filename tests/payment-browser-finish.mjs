const task = await taskSpace('ntu-kebiao payment verification');
console.log('Closing payment evidence browser space ' + task.spaceId);
await task.finish({keep: []});
